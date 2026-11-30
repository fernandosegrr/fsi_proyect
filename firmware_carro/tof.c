/*
 * tof.c — Sensor láser VL53L0X en C puro (ver tof.h).
 *
 * Cada lectura cruda se clasifica así:
 *   8190, 65535 o más de TOF_LIBRE_MM  → LIBRE (nada a la vista). Un valor lejano REAL rompe la racha de "cerca" al instante; un "sin eco" (8190, 65535)
 *                                       aislado no (hasta TOF_PERDIDAS_TOLERADAS seguidos, SEG=3): en una pata o un borde delgado el sensor alterna eco y "sin eco".
 *   menos de TOF_MIN_VALIDO_MM          → basura del sensor: se ignora del todo.
 *   el resto                            → medida válida; si es menor de TOF_PARO_MM suma a la racha de "cerca".
 * El valor que se informa es la mediana de las últimas 3 (un pico suelto no cambia nada); "libre" cuenta como TOF_LIBRE_MM.
 * Si el bus falla TOF_ERRORES_MAX veces seguidas, o pasan TOF_SIN_DATOS_MS sin ninguna lectura, el sensor se da por caído y no se vuelve a usar.
 */

#include <stddef.h>
#include <stdint.h>
#include "tof.h"
#include "hw_sensores.h"
#include "config.h"

static int      vivo            = 0;
static int      eventos         = 0;
static int      errores         = 0;
static uint32_t proximo_ms      = 0;    /* hora de la siguiente pregunta "¿hay medida lista?" */
static uint32_t ultima_lectura_ms = 0;
static int      hay_lectura     = 0;
static int      arranque_marcado = 0;   /* 1 cuando ya se anotó la hora desde la que se cuenta el tiempo sin datos */
static int      valida          = 0;
static int      umbral_paro_mm  = TOF_PARO_MM;
static int      umbral_bloqueo_mm = TOF_BLOQUEO_MM;
static int      cerca_seguidas  = 0;
static int      ultimas[TOF_PARO_LECTURAS];   /* las últimas lecturas válidas cercanas (para informar la mayor) */
static int      perdidas_seguidas = 0;        /* SEG=3: «sin eco» seguidos (no rompen la racha de cerca hasta pasar de TOF_PERDIDAS_TOLERADAS) */
static int      bloqueo_seguidas = 0;         /* SEG=2: lecturas válidas seguidas por debajo de TOF_BLOQUEO_MM */
static int      ultimas_bloqueo[TOF_PARO_LECTURAS];
/* Dónde se guarda la próxima lectura de cada lista. Van aparte de las cuentas de «seguidas»: esas se detienen en 1000 y, usadas como índice, dejaban de recorrer la
 * lista (tras ~33 s frente a algo, TOF_PARO:<mm> podía llevar una distancia vieja en una de las casillas). */
static int      indice_cerca = 0, indice_bloqueo = 0;
static int      ventana[3];                   /* para la mediana */
static int      ventana_val[3];               /* validez paralela a ventana (mayoria de 3) */
static int      ventana_n       = 0;
static int      filtrado        = TOF_LIBRE_MM;
static uint32_t total_lecturas  = 0;
static int      reintentos_arranque = 0;   /* reintentos de inicio en este arranque (setup) */
static int      reintentos_total    = 0;   /* ...y los que se hicieron después */
static uint32_t proximo_reintento_ms = 0;  /* cuándo toca volver a intentar si el sensor no está vivo */
static int      hay_reintento_programado = 0;

static void caer(void)
{
    if (vivo) {
        eventos |= TOF_EVT_MAL;
    }
    vivo = 0;
    cerca_seguidas = 0;
    bloqueo_seguidas = 0;
    valida = 0;
    ventana_val[0] = ventana_val[1] = ventana_val[2] = 0;
    hay_reintento_programado = 0;   /* el primer reintento se programa en la siguiente vuelta, TOF_REINTENTO_MS después */
}

/* El historial de arranques va empaquetado en un entero: los TOF_HIST_ARRANQUES dígitos hexadecimales de abajo (reintentos de cada arranque, el más nuevo a la derecha) y arriba, en los bits 20 a 22, cuántos hay anotados. */
static void anotar_arranque(int reintentos)
{
    int guardado = hw_tof_hist_leer();
    int n = (guardado < 0) ? 0 : (guardado >> 20) & 7;
    int digitos = (guardado < 0) ? 0 : (guardado & 0xFFFFF);

    digitos = ((digitos << 4) | (reintentos > 15 ? 15 : reintentos)) & 0xFFFFF;
    if (n < TOF_HIST_ARRANQUES) {
        n++;
    }
    hw_tof_hist_guardar((n << 20) | digitos);
}

void tof_historial(int *n, int *con_reintentos, int *empaquetado)
{
    int guardado = hw_tof_hist_leer();
    int cuantos = (guardado < 0) ? 0 : (guardado >> 20) & 7;
    int digitos = (guardado < 0) ? 0 : (guardado & 0xFFFFF);
    int i, con = 0;

    for (i = 0; i < cuantos; i++) {
        if (((digitos >> (4 * i)) & 15) > 0) {
            con++;
        }
    }
    if (n != NULL) *n = cuantos;
    if (con_reintentos != NULL) *con_reintentos = con;
    if (empaquetado != NULL) *empaquetado = digitos;
}

int tof_reintentos_arranque(void) { return reintentos_arranque; }
int tof_reintentos(void)          { return reintentos_total; }

int tof_iniciar(void)
{
    int intento;

    reintentos_arranque = 0;
    reintentos_total = 0;
    hay_reintento_programado = 0;
    vivo = 0;
    errores = 0;
    hay_lectura = 0;
    arranque_marcado = 0;
    valida = 0;
    umbral_paro_mm = TOF_PARO_MM;
    umbral_bloqueo_mm = TOF_BLOQUEO_MM;
    cerca_seguidas = 0;
    bloqueo_seguidas = 0;
    perdidas_seguidas = 0;
    ventana_n = 0;
    ventana_val[0] = ventana_val[1] = ventana_val[2] = 0;
    filtrado = TOF_LIBRE_MM;
    total_lecturas = 0;
    proximo_ms = 0;
    for (intento = 0; intento < TOF_INTENTOS_INICIO && !vivo; intento++) {
        if (intento > 0) {
            hw_demora_ms(TOF_PAUSA_INICIO_MS);   /* el sensor a veces se está despertando: se espera y se reintenta */
            reintentos_arranque++;
        }
        if (hw_tof_iniciar()) {
            vivo = 1;
        }
    }
    reintentos_total = reintentos_arranque;
    anotar_arranque(reintentos_arranque);
    return vivo;
}

static int mediana3(int a, int b, int c)
{
    if (a > b) { int t = a; a = b; b = t; }
    if (b > c) { int t = b; b = c; c = t; }
    if (a > b) { b = a; }
    return b;
}

/* Una lectura cruda ya recibida. */
static void procesar(int crudo, uint32_t ahora_ms)
{
    int valor;
    int es_valida;

    ultima_lectura_ms = ahora_ms;
    hay_lectura = 1;
    errores = 0;
    total_lecturas++;

    if (crudo < TOF_MIN_VALIDO_MM && crudo >= 0) {
        return;                                          /* basura: ni libre ni cerca */
    }
    if (crudo < 0 || crudo == 8190 || crudo == 65535 || crudo > TOF_LIBRE_MM) {
        const int sin_eco = (crudo < 0 || crudo == 8190 || crudo == 65535);

        es_valida = 0;
        if (sin_eco) {
            if (perdidas_seguidas < 1000) {
                perdidas_seguidas++;
            }
            if (perdidas_seguidas > TOF_PERDIDAS_TOLERADAS) {   /* un «sin eco» aislado entre dos cercanas no rompe la racha */
                cerca_seguidas = 0;
                bloqueo_seguidas = 0;
            }
        } else {
            perdidas_seguidas = 0;                               /* una lectura lejana REAL sí la rompe de inmediato */
            cerca_seguidas = 0;
            bloqueo_seguidas = 0;
        }
        valor = TOF_LIBRE_MM;
    } else {
        es_valida = 1;
        perdidas_seguidas = 0;
        valor = crudo;
        if (crudo < umbral_bloqueo_mm) {
            ultimas_bloqueo[indice_bloqueo] = crudo;
            indice_bloqueo = (indice_bloqueo + 1) % TOF_PARO_LECTURAS;
            if (bloqueo_seguidas < 1000) {
                bloqueo_seguidas++;
            }
        } else {
            bloqueo_seguidas = 0;
        }
        if (crudo < umbral_paro_mm) {
            ultimas[indice_cerca] = crudo;
            indice_cerca = (indice_cerca + 1) % TOF_PARO_LECTURAS;
            if (cerca_seguidas < 1000) {
                cerca_seguidas++;
            }
        } else {
            cerca_seguidas = 0;
        }
    }

    if (ventana_n < 3) {
        int i;

        for (i = ventana_n; i < 3; i++) {
            ventana[i] = valor;                          /* la primera lectura llena la ventana */
            ventana_val[i] = es_valida;
        }
        ventana_n = 3;
    } else {
        ventana[0] = ventana[1];
        ventana[1] = ventana[2];
        ventana[2] = valor;
        ventana_val[0] = ventana_val[1];
        ventana_val[1] = ventana_val[2];
        ventana_val[2] = es_valida;
    }
    filtrado = mediana3(ventana[0], ventana[1], ventana[2]);
    valida = (ventana_val[0] + ventana_val[1] + ventana_val[2] >= 2) ? 1 : 0;
}

void tof_probar_lectura(int mm_crudo, uint32_t ahora_ms)
{
    procesar(mm_crudo, ahora_ms);
}

void tof_actualizar(uint32_t ahora_ms, int puede_bloquear)
{
    int listo;
    int crudo = 0;

    if (!vivo) {
        /* Sin sensor: cada TOF_REINTENTO_MS se pregunta si contesta (una sola transacción del bus) y, si contesta y el carro está quieto, se vuelve a iniciar. */
        if (!hay_reintento_programado) {
            hay_reintento_programado = 1;
            proximo_reintento_ms = ahora_ms + TOF_REINTENTO_MS;
            return;
        }
        if ((int32_t)(ahora_ms - proximo_reintento_ms) < 0) {
            return;
        }
        if (!puede_bloquear) {
            proximo_reintento_ms = ahora_ms + 500u;   /* con el carro en marcha no se hace nada que espere: se vuelve a mirar en medio segundo */
            return;
        }
        proximo_reintento_ms = ahora_ms + TOF_REINTENTO_MS;
        if (!hw_i2c_presente(TOF_DIRECCION)) {
            return;   /* ni contesta en el bus (cable, sin energía): no hay nada que iniciar */
        }
        reintentos_total++;
        if (hw_tof_iniciar()) {
            vivo = 1;
            errores = 0;
            hay_lectura = 0;
            arranque_marcado = 0;
            ventana_n = 0;
            ventana_val[0] = ventana_val[1] = ventana_val[2] = 0;
            proximo_ms = 0;
            eventos |= TOF_EVT_RECUPERADO;
        }
        return;
    }
    if (!hay_lectura && !arranque_marcado) {
        arranque_marcado = 1;
        ultima_lectura_ms = ahora_ms;                    /* desde aquí se cuenta el tiempo sin datos */
    }
    if ((uint32_t)(ahora_ms - ultima_lectura_ms) > TOF_SIN_DATOS_MS) {
        caer();                                          /* el sensor dejó de entregar medidas */
        return;
    }
    if ((int32_t)(ahora_ms - proximo_ms) < 0) {
        return;
    }
    listo = hw_tof_listo();
    if (listo < 0) {
        errores++;
        proximo_ms = ahora_ms + TOF_SONDEO_MS;
        if (errores >= TOF_ERRORES_MAX) {
            caer();
        }
        return;
    }
    if (!listo) {
        proximo_ms = ahora_ms + TOF_SONDEO_MS;
        return;
    }
    if (hw_tof_leer(&crudo) != 0) {
        errores++;
        proximo_ms = ahora_ms + TOF_SONDEO_MS;
        if (errores >= TOF_ERRORES_MAX) {
            caer();
        }
        return;
    }
    procesar(crudo, ahora_ms);
    proximo_ms = ahora_ms + TOF_PERIODO_MS - 8u;       /* la siguiente medida tarda ~TOF_PERIODO_MS: se empieza a preguntar un poco antes */
}

int tof_vivo(void)         { return vivo; }
int tof_mm(void)           { return filtrado; }
int tof_valida(void)       { return valida; }

int tof_cerca_confirmada(void)
{
    int i, mayor = 0;

    if (!vivo || cerca_seguidas < TOF_PARO_LECTURAS) {
        return 0;
    }
    for (i = 0; i < TOF_PARO_LECTURAS; i++) {
        if (ultimas[i] > mayor) {
            mayor = ultimas[i];
        }
    }
    return mayor;
}

int tof_bloqueo_confirmado(void)
{
    int i, mayor = 0;

    if (!vivo || bloqueo_seguidas < TOF_PARO_LECTURAS) {
        return 0;
    }
    for (i = 0; i < TOF_PARO_LECTURAS; i++) {
        if (ultimas_bloqueo[i] > mayor) {
            mayor = ultimas_bloqueo[i];
        }
    }
    return mayor;
}

int tof_tomar_eventos(void)
{
    int e = eventos;

    eventos = 0;
    return e;
}

uint32_t tof_lecturas(void)
{
    return total_lecturas;
}

void tof_poner_umbrales_auto(int paro_mm, int bloqueo_mm)
{
    int nuevo_paro = (paro_mm < TOF_PARO_MM) ? TOF_PARO_MM : paro_mm;
    int nuevo_bloqueo = (bloqueo_mm < TOF_BLOQUEO_MM) ? TOF_BLOQUEO_MM : bloqueo_mm;

    if (nuevo_bloqueo < nuevo_paro + 30) {
        nuevo_bloqueo = nuevo_paro + 30;
    }
    if (nuevo_paro != umbral_paro_mm || nuevo_bloqueo != umbral_bloqueo_mm) {
        umbral_paro_mm = nuevo_paro;
        umbral_bloqueo_mm = nuevo_bloqueo;
        cerca_seguidas = 0;
        bloqueo_seguidas = 0;
    }
}

int tof_umbral_paro_actual(void)
{
    return umbral_paro_mm;
}

int tof_umbral_bloqueo_actual(void)
{
    return umbral_bloqueo_mm;
}
