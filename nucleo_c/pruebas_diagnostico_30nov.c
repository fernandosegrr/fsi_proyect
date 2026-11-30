/*
 * pruebas_diagnostico_30nov.c — Regresión para los fallos físicos del 27 y 30-nov-2026:
 *   1. Varios GIRO_TIMEOUT seguidos o giro atascado (cn_20261127_144208 / cn_20261130_100158).
 *   2. Carrera GIRO_ERROR:ocupado tras abortar un giro (cn_20261130_100213) y espera de bit 16 giro_ocupado.
 *   3. Guardia de giro con medido < 0 (cn_20261130_100353): no cae a cálculo por tiempo de 90°.
 *   4. guardia_giro -> AYUDA -> ayuda_continuar -> VUELTA_AVANZAR (cn_20261130_100653): esq_en_giro limpio.
 *   5. Reincorporación tras GIRO_TIMEOUT parcial (> 20° de error en GIRO1): replanea en PAUSA1.
 *   6. ToF sin frescura en plena marcha con autoridad_laser=1: detiene seguro y no maniobra solo por visión.
 */

#include <stdio.h>
#include <string.h>
#include "navegador.h"
#include "calibracion.h"

static int casos = 0;
static int fallos = 0;

static void caso(const char *nombre, int ok)
{
    casos++;
    if (!ok) {
        fallos++;
    }
    printf("%s  %s\n", ok ? "OK   " : "FALLO", nombre);
}

static void preparar_recta(Navegador *nav, uint32_t t0)
{
    static const Punto RECTA[] = { {0, 5}, {0, 4}, {0, 3}, {0, 2}, {0, 1}, {0, 0} };
    CalibracionCarro cal;

    cal_defecto(&cal);
    cal.ms_por_cm_x10 = 217;   /* ~46.1 cm/s medido el 27-nov */
    cal_poner_desplazamiento(&cal, CAL_LADO_IZQUIERDA, 820, -486);
    cal_poner_desplazamiento_grados(&cal, CAL_LADO_IZQUIERDA, 90);
    cal_poner_desplazamiento(&cal, CAL_LADO_DERECHA, 2455, 99);
    cal_poner_desplazamiento_grados(&cal, CAL_LADO_DERECHA, 90);
    navegador_iniciar(nav);
    navegador_poner_calibracion(nav, &cal);
    navegador_poner_giroscopio(nav, 1);
    navegador_poner_sensor_distancia(nav, 1);
    navegador_poner_autoridad_laser(nav, 1);
    navegador_poner_requiere_camara(nav, 1);
    navegador_poner_pedir_ayuda(nav, 1);
    navegador_cargar_ruta(nav, RECTA, (int)(sizeof RECTA / sizeof RECTA[0]));
    navegador_comenzar(nav, t0);
}

static ResultadoObstaculos cuadro_vacio(void)
{
    ResultadoObstaculos obs;

    memset(&obs, 0, sizeof obs);
    obs.filas = 17;
    obs.columnas = 24;
    obs.fila_minima_usada = 8;
    return obs;
}

static ResultadoObstaculos cuadro_centro(int fuentes, int cercania)
{
    ResultadoObstaculos obs = cuadro_vacio();
    int f, c;

    obs.zona[ZONA_CENTRO].hay_obstaculo = 1;
    obs.zona[ZONA_CENTRO].cercania = cercania;
    obs.zona[ZONA_CENTRO].celdas = 24;
    obs.fuentes_vision[ZONA_CENTRO] = fuentes;
    for (f = 12; f < 17; f++) {
        for (c = 8; c < 16; c++) {
            obs.no_piso[f][c] = 1;
        }
    }
    return obs;
}

static int abs_i(int x) { return x < 0 ? -x : x; }

static int dist_rumbo(int a, int b)
{
    int d = (a - b) % 360;

    if (d > 180) d -= 360;
    if (d < -180) d += 360;
    return abs_i(d);
}

static int revisar_diag_contiene(Navegador *nav, const char *sub)
{
    char linea[NAV_DIAG_LARGO];
    int encontrado = 0;

    while (navegador_diag_siguiente(nav, linea, sizeof linea)) {
        if (strstr(linea, sub) != NULL) {
            encontrado = 1;
        }
    }
    return encontrado;
}

/* 1. Reproduccion cn_20261127_144208 / cn_20261130_100158: giros trabados o timeouts seguidos -> AYUDA segura. */
static void prueba_giros_atascados(void)
{
    Navegador nav;
    ResultadoObstaculos vacio = cuadro_vacio();
    int g = 0;
    uint32_t t;
    ComandoNav cmd;

    /* 1a. Un solo GIRO_TIMEOUT con real_x10=2 de 90° (cn_20261127_144208 / 100158): corta en AYUDA sin seguir avanzando ni insistir. */
    preparar_recta(&nav, 0u);
    for (t = 50u; t <= 400u; t += 50u) {
        navegador_aporte_sens_imu(&nav, 1800, 1, 0, 0, 1, t);
        navegador_tick(&nav, t, &vacio);
    }
    navegador_aporte_sens_imu(&nav, 240, 1, 1, 0, 1, 450u);
    navegador_aporte_tof_paro(&nav, 135, 450u);
    cmd = navegador_tick(&nav, 450u, &vacio);
    for (t = 500u; t <= 1200u && nav.estado != NAV_ESQUIVANDO; t += 50u) {
        navegador_aporte_sens_imu(&nav, 240, 1, 1, 0, 1, t);
        cmd = navegador_tick(&nav, t, &vacio);
    }
    caso("30-nov atasco: entra a ESQUIVANDO (primer giro)", nav.estado == NAV_ESQUIVANDO && navegador_tomar_giro_fw(&nav, &g) && g != 0);
    navegador_aporte_giro(&nav, NAV_GIRO_TIMEOUT, 2, 1850, 100, t + 50u);
    navegador_aporte_sens_imu(&nav, 240, 1, 1, 2, 1, t + 50u);
    cmd = navegador_tick(&nav, t + 50u, &vacio);
    caso("30-nov atasco (real_x10=2/90): STOP y AYUDA con NAV_CAUSA_GIRO_ATASCADO sin insistir",
         cmd == NAV_CMD_STOP && nav.estado == NAV_AYUDA && nav.error_causa == NAV_CAUSA_GIRO_ATASCADO);

    /* 1b. Dos GIRO_TIMEOUT consecutivos parciales (45° de 90° cada uno): el segundo corta en AYUDA. */
    preparar_recta(&nav, 0u);
    for (t = 50u; t <= 400u; t += 50u) {
        navegador_aporte_sens_imu(&nav, 1800, 1, 0, 0, 1, t);
        navegador_tick(&nav, t, &vacio);
    }
    navegador_aporte_sens_imu(&nav, 240, 1, 1, 0, 1, 450u);
    navegador_aporte_tof_paro(&nav, 135, 450u);
    navegador_tick(&nav, 450u, &vacio);
    for (t = 500u; t <= 1200u && nav.estado != NAV_ESQUIVANDO; t += 50u) {
        navegador_aporte_sens_imu(&nav, 240, 1, 1, 0, 1, t);
        navegador_tick(&nav, t, &vacio);
    }
    (void)navegador_tomar_giro_fw(&nav, &g);
    navegador_aporte_giro(&nav, NAV_GIRO_TIMEOUT, (g > 0 ? 450 : -450), 1850, 100, t + 50u);
    navegador_tick(&nav, t + 50u, &vacio);
    caso("30-nov primer timeout parcial (50 %): aun permite continuar o replanear", nav.estado != NAV_AYUDA);
    nav.giro_fw_caido = 0;   /* fuerza segundo intento por giroscopio */
    navegador_poner_giroscopio(&nav, 1);
    nav.estado = NAV_ESQUIVANDO;
    nav.fase = NAV_FASE_GIRAR;
    nav.cmd_pedido = 90;
    nav.giro_fw = 1;
    nav.giro_fw_estado = 0;
    nav.cmd_actual = NAV_CMD_LEFT;
    navegador_aporte_giro(&nav, NAV_GIRO_TIMEOUT, 450, 1850, 100, t + 100u);
    cmd = navegador_tick(&nav, t + 100u, &vacio);
    caso("30-nov segundo GIRO_TIMEOUT consecutivo: STOP y AYUDA con NAV_CAUSA_GIRO_ATASCADO",
         cmd == NAV_CMD_STOP && nav.estado == NAV_AYUDA && nav.error_causa == NAV_CAUSA_GIRO_ATASCADO);
}

/* 2. Reproduccion cn_20261130_100213: GIRO_ERROR:ocupado y sincronizacion giro_ocupado (bit 16). */
static void prueba_giro_ocupado_sin_caer_a_tiempo(void)
{
    Navegador nav;
    ResultadoObstaculos vacio = cuadro_vacio();
    int g = 0, cmd_giro;
    uint32_t t;

    preparar_recta(&nav, 0u);
    for (t = 50u; t <= 400u; t += 50u) {
        navegador_aporte_sens_imu(&nav, 1800, 1, 0, 0, 1, t);
        navegador_tick(&nav, t, &vacio);
    }
    navegador_aporte_sens_imu(&nav, 240, 1, 1, 0, 1, 450u);
    navegador_aporte_tof_paro(&nav, 135, 450u);
    navegador_tick(&nav, 450u, &vacio);
    /* Simulamos que el firmware aun reporta bit 16 giro_ocupado=1 en SENS justo cuando empieza el giro. */
    navegador_poner_giro_fw_ocupado(&nav, 1, 450u);
    for (t = 500u; t <= 1200u && nav.estado != NAV_ESQUIVANDO; t += 50u) {
        navegador_poner_giro_fw_ocupado(&nav, 1, t);
        navegador_aporte_sens_imu(&nav, 240, 1, 1, 0, 1, t);
        navegador_tick(&nav, t, &vacio);
    }
    cmd_giro = navegador_tomar_giro_fw(&nav, &g);
    caso("30-nov giro_ocupado=1 en SENS: difiere GIRAR: hasta que firmware desocupe",
         nav.estado == NAV_ESQUIVANDO && cmd_giro == 0 && nav.giro_fw_reintento_pendiente == 1);

    /* Cuando firmware desocupa (bit 16 = 0), el siguiente tick emite el GIRAR pendiente. */
    t += 50u;
    navegador_poner_giro_fw_ocupado(&nav, 0, t);
    navegador_aporte_sens_imu(&nav, 240, 1, 1, 0, 1, t);
    navegador_tick(&nav, t, &vacio);
    cmd_giro = navegador_tomar_giro_fw(&nav, &g);
    caso("30-nov al despejar bit 16: emite GIRAR: por giroscopio (sin caer a tiempo)", cmd_giro == 1 && g != 0 && nav.giro_fw_caido == 0);

    /* Si aun asi responde GIRO_ERROR:ocupado, espera 300 ms y reintenta sin caer a tiempo. */
    navegador_aporte_giro(&nav, NAV_GIRO_ERROR_OCUPADO, 0, 0, 100, t + 20u);
    caso("30-nov GIRO_ERROR:ocupado: NO cae a giro por tiempo (giro_fw_caido=0)",
         nav.giro_fw == 1 && nav.giro_fw_caido == 0 && nav.giro_fw_reintento_pendiente == 1);
    navegador_tick(&nav, t + 100u, &vacio);
    caso("... espera NAV_PAUSA_ASENTAR_MS antes de reintentar", navegador_tomar_giro_fw(&nav, &g) == 0);
    navegador_aporte_sens_imu(&nav, 240, 1, 1, 0, 1, t + 400u);
    navegador_tick(&nav, t + 400u, &vacio);
    caso("... pasado el reposo reintenta GIRAR por angulo", navegador_tomar_giro_fw(&nav, &g) == 1 && nav.giro_fw_caido == 0);
}

/* 3. Reproduccion cn_20261130_100353: guardia_giro cuando medido < 0 (-3.3°). */
static void prueba_guardia_giro_medido_negativo(void)
{
    Navegador nav;
    ResultadoObstaculos vacio = cuadro_vacio();
    int g = 0;
    uint32_t t;

    preparar_recta(&nav, 0u);
    for (t = 50u; t <= 400u; t += 50u) {
        navegador_aporte_sens_imu(&nav, 1800, 1, 0, 0, 1, t);
        navegador_tick(&nav, t, &vacio);
    }
    navegador_aporte_sens_imu(&nav, 240, 1, 1, 0, 1, 450u);
    navegador_aporte_tof_paro(&nav, 135, 450u);
    navegador_tick(&nav, 450u, &vacio);
    for (t = 500u; t <= 1200u && nav.estado != NAV_ESQUIVANDO; t += 50u) {
        navegador_aporte_sens_imu(&nav, 240, 1, 1, 0, 1, t);
        navegador_tick(&nav, t, &vacio);
    }
    (void)navegador_tomar_giro_fw(&nav, &g);
    /* Carro trabado jalonea -3.3° en contra y guardia_giro corta por lectura cercana <= guardia_mm. */
    t += 200u;
    if (nav.cmd_actual == NAV_CMD_LEFT) {
        navegador_aporte_sens_imu(&nav, 120, 1, 1, -33, 1, t);
    } else {
        navegador_aporte_sens_imu(&nav, 120, 1, 1, 33, 1, t);
    }
    navegador_tick(&nav, t, &vacio);
    caso("30-nov guardia_giro con medido < 0 (-3.3 deg): pasa a AYUDA con pose real (~3 deg, NO 90 deg por tiempo)",
         nav.estado == NAV_AYUDA && dist_rumbo(nav.rumbo_grados, 0) <= 6);
}

/* 4. Reproduccion cn_20261130_100653: guardia_giro -> AYUDA -> ayuda_continuar -> VUELTA_AVANZAR sin esq_en_giro=1. */
static void prueba_ayuda_limpia_esq_en_giro(void)
{
    Navegador nav;
    ResultadoObstaculos vacio = cuadro_vacio();
    ResultadoObstaculos bloqueado = cuadro_centro(3, 3);
    int g = 0;
    uint32_t t;
    ComandoNav cmd;

    preparar_recta(&nav, 0u);
    for (t = 50u; t <= 400u; t += 50u) {
        navegador_aporte_sens_imu(&nav, 1800, 1, 0, 0, 1, t);
        navegador_tick(&nav, t, &vacio);
    }
    navegador_aporte_sens_imu(&nav, 240, 1, 1, 0, 1, 450u);
    navegador_aporte_tof_paro(&nav, 135, 450u);
    navegador_tick(&nav, 450u, &vacio);
    for (t = 500u; t <= 1200u && nav.estado != NAV_ESQUIVANDO; t += 50u) {
        navegador_aporte_sens_imu(&nav, 240, 1, 1, 0, 1, t);
        navegador_tick(&nav, t, &vacio);
    }
    (void)navegador_tomar_giro_fw(&nav, &g);
    t += 150u;
    navegador_aporte_sens_imu(&nav, 120, 1, 1, 0, 1, t);
    navegador_tick(&nav, t, &vacio);
    caso("30-nov en AYUDA por guardia_giro: esq_en_giro ya es 0", nav.estado == NAV_AYUDA && nav.esq_en_giro == 0);

    navegador_ayuda_continuar(&nav, t + 100u);
    caso("30-nov tras ayuda_continuar: esq_en_giro=0", nav.esq_en_giro == 0 && nav.estado == NAV_REINCORPORANDO);

    /* Simular desplazamiento lateral previo para forzar un tramo de AVANZAR en reincorporacion. */
    nav.x_mm = nav.base_x_mm = nav.prev_x_mm = 300;
    for (t = t + 150u; t <= 5000u && nav.reinc_fase != NAV_RF_AVANZAR; t += 50u) {
        navegador_aporte_sens_imu(&nav, 1800, 1, 0, 0, 1, t);
        navegador_tick(&nav, t, &vacio);
        if (navegador_tomar_giro_fw(&nav, &g)) {
            navegador_aporte_giro(&nav, NAV_GIRO_OK, g * 10, 400, 100, t + 20u);
        }
    }
    /* Ya en AVANZAR de reincorporacion: obstaculo al frente NO debe ser ignorado como ignorada_girando. */
    (void)revisar_diag_contiene(&nav, "x");
    navegador_aporte_sens_imu(&nav, 200, 1, 1, 0, 1, t + 50u);
    cmd = navegador_tick(&nav, t + 50u, &bloqueado);
    cmd = navegador_tick(&nav, t + 100u, &bloqueado);
    (void)cmd;
    caso("30-nov en VUELTA_AVANZAR tras ayuda_continuar: NO ignora cuadros por esq_en_giro",
         nav.esq_en_giro == 0 && !revisar_diag_contiene(&nav, "ignorada_girando"));
}

/* 5. Reincorporacion con giro parcial (> 20° de error en PAUSA1): red de seguridad replanea antes de avanzar. */
static void prueba_reincorporacion_replanea_rumbo(void)
{
    Navegador nav;
    ResultadoObstaculos vacio = cuadro_vacio();
    int g = 0;
    uint32_t t;

    preparar_recta(&nav, 0u);
    nav.x_mm = nav.base_x_mm = nav.prev_x_mm = 300;   /* desviado 30 cm a la derecha dentro de la ruta (0,1000)->(0,0) */
    nav.y_mm = nav.base_y_mm = nav.prev_y_mm = 700;
    nav.rumbo_grados = nav.base_rumbo_grados = 0;
    nav.rumbo_x10 = nav.base_rumbo_x10 = 0;
    nav.estado = NAV_REINCORPORANDO;
    nav.reinc_fase = NAV_RF_PLAN;
    nav.reinc_t_fase_ms = 0u;
    nav.t_ultimo_ms = 0u;
    nav.t_ultimo_cuadro_ms = 0u;
    nav.tof_visto_vivo = 1;
    nav.tof_vivo = 1;
    nav.tof_t_ms = 0u;

    for (t = 50u; t <= 1200u && nav.reinc_fase != NAV_RF_GIRO1; t += 50u) {
        navegador_aporte_sens_imu(&nav, 1800, 1, 0, 0, 1, t);
        navegador_tick(&nav, t, &vacio);
    }
    caso("30-nov reinc planifica GIRO1", nav.reinc_fase == NAV_RF_GIRO1 && navegador_tomar_giro_fw(&nav, &g) && g != 0);
    /* Simulamos que el carro giro 45 grados menos de lo planeado (error de rumbo > 20 grados). */
    navegador_aporte_giro(&nav, NAV_GIRO_ERROR_CON_DATOS, (g > 0 ? g * 10 - 450 : g * 10 + 450), 600, 100, t + 50u);
    navegador_tick(&nav, t + 50u, &vacio);
    caso("... entra a PAUSA1", nav.reinc_fase == NAV_RF_PAUSA1);
    for (t += 100u; t <= 3000u; t += 50u) {
        navegador_aporte_sens_imu(&nav, 1800, 1, 0, 0, 1, t);
        navegador_tick(&nav, t, &vacio);
        if (nav.reinc_fase == NAV_RF_PLAN && nav.reinc_correcciones >= 1) {
            break;
        }
    }
    caso("30-nov error de rumbo > 20 deg tras GIRO1: replanea en PAUSA1 en vez de avanzar torcido",
         nav.reinc_fase == NAV_RF_PLAN && nav.reinc_correcciones >= 1);
}

/* 6. B3: con autoridad_laser=1, si ToF pierde frescura en marcha NO esquiva guiado solo por vision. */
static void prueba_tof_sin_frescura_no_esquiva_por_vision(void)
{
    Navegador nav;
    ResultadoObstaculos vacio = cuadro_vacio();
    ResultadoObstaculos sombra_fuerte = cuadro_centro(3, 3);
    uint32_t t;
    ComandoNav cmd = NAV_CMD_STOP;

    preparar_recta(&nav, 0u);
    for (t = 50u; t <= 400u; t += 50u) {
        navegador_aporte_sens_imu(&nav, 1800, 1, 0, 0, 1, t);
        cmd = navegador_tick(&nav, t, &vacio);
    }
    caso("30-nov B3 con ToF fresco y vivo: avanza FORWARD", cmd == NAV_CMD_FORWARD && nav.estado == NAV_SIGUIENDO);

    /* Dejan de llegar lecturas SENS (> 400 ms = sin frescura) mientras vision grita obstaculo fuerte. */
    for (t = 450u; t <= 950u; t += 50u) {
        cmd = navegador_tick(&nav, t, &sombra_fuerte);
    }
    caso("30-nov B3 al caer frescura ToF: STOP inmediato y NO entra a ESQUIVANDO por vision sola",
         cmd == NAV_CMD_STOP && nav.estado != NAV_ESQUIVANDO);

    for (; t <= 1600u; t += 50u) {
        cmd = navegador_tick(&nav, t, &sombra_fuerte);
    }
    caso("30-nov B3 sin ToF fresco sostenido (> 600 ms): pide AYUDA con NAV_CAUSA_SIN_LASER",
         cmd == NAV_CMD_STOP && nav.estado == NAV_AYUDA && nav.error_causa == NAV_CAUSA_SIN_LASER);
}

int main(void)
{
    printf("=== Pruebas de regresion diagnostico 30-nov ===\n");
    prueba_giros_atascados();
    prueba_giro_ocupado_sin_caer_a_tiempo();
    prueba_guardia_giro_medido_negativo();
    prueba_ayuda_limpia_esq_en_giro();
    prueba_reincorporacion_replanea_rumbo();
    prueba_tof_sin_frescura_no_esquiva_por_vision();
    printf("\n%d casos, %d fallos\n", casos, fallos);
    return fallos == 0 ? 0 : 1;
}
