/*
 * ObstaculosNativa.kt — Declara las funciones en C del detector de obstáculos por color de piso.
 *
 * GUÍA DE LECTURA
 *  1. `external` significa "la implementación está en código nativo (C)": está en
 *     app/src/main/cpp/puente.c y llama a nucleo_c/obstaculos.c.
 *  2. La imagen entra como bytes RGB (R, G, B, R, G, B...), fila por fila, de CUALQUIER tamaño
 *     razonable (de 30x30 a 640x480): el ancho y el alto se pasan en cada llamada. El detector
 *     la divide en celdas de 10x10 píxeles; con 240x176 (el modo de la cámara real) son 24x17.
 *  3. analizar() usa la configuración por defecto y devuelve 10 enteros.
 *     analizarConfig() usa una configuración que se puede cambiar en vivo y devuelve además el
 *     tamaño de la rejilla, la franja de referencia, el estado del modelo del piso (varios
 *     colores, aprendizaje, cambio de piso) y la máscara de celdas "no piso" (para dibujarlas).
 *     Los índices están más abajo.
 *  4. Todo lo que depende del tamaño (franja de referencia, fila mínima) va como proporción en
 *     MILÉSIMAS (500 = 0.5), así la misma configuración vale para cualquier tamaño de imagen.
 */
package com.fsi.carro

object ObstaculosNativa {

    init {
        System.loadLibrary("carro_nativo")
    }

    /** Tamaño de REFERENCIA (320x240): lo usan el benchmark y las imágenes de prueba. */
    const val ANCHO = 320
    const val ALTO = 240

    /** Tamaño de los cuadros de la cámara real del carro (Freenove en HQVGA). Es el de partida de la pantalla de visión. */
    const val ANCHO_CAMARA = 240
    const val ALTO_CAMARA = 176

    const val LADO_CELDA = 10   // cada celda mide 10x10 píxeles

    /** Columnas y filas de celdas de una imagen de ese tamaño (igual que obstaculos_columnas_de / obstaculos_filas_de). */
    fun columnasDe(ancho: Int) = ancho / LADO_CELDA
    fun filasDe(alto: Int) = alto / LADO_CELDA

    // Posiciones dentro del arreglo que devuelve analizar().
    const val CODIGO = 0            // 0 = bien; negativo = error
    const val HAY_IZQUIERDA = 1
    const val CERCANIA_IZQUIERDA = 2   // 0 = nada, 1 = lejos, 2 = media, 3 = muy cerca
    const val HAY_CENTRO = 3
    const val CERCANIA_CENTRO = 4
    const val HAY_DERECHA = 5
    const val CERCANIA_DERECHA = 6
    const val REF_R = 7             // color de referencia del piso
    const val REF_G = 8
    const val REF_B = 9

    // analizarConfig() devuelve los 10 de arriba y después este encabezado y la máscara.
    const val COLUMNAS_USADAS = 10      // columnas de la rejilla de ESTE análisis
    const val FILAS_USADAS = 11
    const val FILA_MINIMA_USADA = 12    // fila donde empieza la zona de avance
    const val REJILLA_CHICA = 13        // 1 = rejilla chica: funciona pero es más tosca
    const val REF_COLUMNA = 14          // franja de referencia del piso (en celdas)
    const val REF_FILA = 15
    const val REF_NCOLUMNAS = 16
    const val REF_NFILAS = 17

    // Estado del modelo del piso (varios colores, aprendizaje continuo y cambio de piso).
    const val GRUPOS_PISO = 18          // cuántos grupos de color del piso se están usando (1 a 4)
    const val FRANJA_TAPADA = 19        // 1 = la franja de referencia estaba tapada: se usó lo aprendido
    const val PISO_REAPRENDIDO = 20     // 1 = en este cuadro se reaprendió el piso (cambió el piso): avisar
    const val APRENDIO = 21             // 1 = en este cuadro el modelo aprendió (carro avanzando y sin obstáculos)
    const val CELDAS_BORDE = 22         // celdas marcadas solo por la señal de bordes
    const val COLORES_GRUPOS = 23       // R, G, B de hasta 4 grupos del piso: 23..34

    const val CELDAS_ZONA = 35           // celdas confirmadas de cada zona (izquierda, centro, derecha): 35, 36 y 37

    // Diagnóstico del cuadro (registro PISO_DIAG).
    const val BRILLO_MEDIO = 38          // brillo medio de la zona de avance, 0 a 255
    const val GANANCIA_MIL = 39          // factor con que se reajustó el brillo del piso (1000 = no se reajustó)
    const val CELDAS_MARCADAS = 40       // celdas "no piso" confirmadas en la zona de avance
    const val MOTIVO = 41                // bits MOTIVO_* (obstaculos.h: OBS_MOTIVO_*)
    const val MOTIVO_OBSTACULO = 1
    const val MOTIVO_FRANJA_TAPADA = 2
    const val MOTIVO_REAJUSTE = 4
    const val MOTIVO_PISO_NUEVO = 8
    const val MOTIVO_PISO_OSCURO = 16
    const val MOTIVO_TODO_NO_PISO = 32

    /** Desde aquí viene la máscara: 1 = celda "no piso", fila por fila (índice INICIO_MASCARA + fila * columnas + columna). */
    const val INICIO_MASCARA = 42

    // Posiciones dentro de la configuración (10 enteros). Las proporciones van en milésimas.
    const val CFG_UMBRAL_COLOR = 0
    const val CFG_MIN_CELDAS = 1
    const val CFG_REF_ANCHO_MIL = 2        // ancho de la franja de referencia
    const val CFG_REF_ALTO_MIL = 3         // alto de la franja de referencia
    const val CFG_REF_CENTRO_X_MIL = 4     // centro de la franja a lo ancho (500 = al centro)
    const val CFG_REF_BORDE_INF_MIL = 5    // borde de abajo de la franja (1000 = pegada abajo)
    const val CFG_FILA_MINIMA_MIL = 6      // fila mínima de la zona de avance (500 = mitad inferior); las de arriba se ignoran
    const val CFG_GRUPOS_PISO = 7          // K: cuántos colores distintos puede tener el piso (1 a 4)
    const val CFG_APRENDIZAJE_MIL = 8      // velocidad de aprendizaje del modelo del piso (milésimas por cuadro; 0 = no aprende)
    const val CFG_USAR_BORDES = 9          // 1 = señal extra de bordes (apagada por defecto: ver docs/obstaculos.md)
    const val CFG_MEJORAS_PISO = 10        // 1 (por defecto) = brillo oscuro, grupos con apoyo mínimo y reajuste de brillo (pisos negros y de 2 colores)
    const val CFG_PISO_FIJO = 11           // 1 = durante una ruta: no se reaprende el piso ni se agregan colores
    const val ENTEROS_CONFIG = 12

    // Resultado de aprenderPisoTerminar (23 enteros) y aprenderPisoTerminarConTof (25 enteros).
    const val APR_CODIGO = 0
    const val APR_GRUPOS = 1
    const val APR_BRILLO_MEDIO = 2
    const val APR_MUY_OSCURO = 3
    const val APR_MUY_VARIADO = 4
    const val APR_DESCARTADO_PCT = 5
    const val APR_CUADROS = 6
    const val APR_COLORES = 7        // R, G, B de hasta 4 grupos: 7..18
    const val APR_PESOS_PCT = 19     // % de celdas de cada color: 19..22
    const val APR_ESTADO_ARRANQUE = 23   // OBS_APRENDER_*
    const val APR_TOF_CM = 24            // distancia medida por el láser en cm (0 si sin lectura fresca/válida)

    const val APR_ESTADO_OK = 0
    const val APR_ESTADO_OK_SOMBRAS_TOF = 1
    const val APR_ESTADO_RECHAZA_OBJETO = 2
    const val APR_ESTADO_RECHAZA_SIN_TOF = 3

    /** Texto corto de los motivos de un cuadro (para PISO_DIAG). */
    fun textoMotivo(motivo: Int): String {
        val partes = ArrayList<String>()
        if (motivo and MOTIVO_OBSTACULO != 0) partes.add("obstaculo")
        if (motivo and MOTIVO_FRANJA_TAPADA != 0) partes.add("franja_tapada")
        if (motivo and MOTIVO_REAJUSTE != 0) partes.add("reajuste_brillo")
        if (motivo and MOTIVO_PISO_NUEVO != 0) partes.add("piso_nuevo")
        if (motivo and MOTIVO_PISO_OSCURO != 0) partes.add("piso_oscuro")
        if (motivo and MOTIVO_TODO_NO_PISO != 0) partes.add("todo_no_piso")
        return if (partes.isEmpty()) "ninguno" else partes.joinToString("+")
    }

    // Códigos de error de obstaculos.h.
    const val ERR_IMAGEN_NULA = -1
    const val ERR_TAMANO = -2
    const val ERR_REFERENCIA = -3
    const val ERR_CONFIG = -4

    /** Analiza una imagen RGB (ancho x alto x 3 bytes) con la configuración por defecto: 10 enteros. */
    external fun analizar(rgb: ByteArray, ancho: Int, alto: Int): IntArray

    /**
     * Igual, pero con una configuración propia (10 enteros), CON MEMORIA del piso entre cuadros y con el detalle de celdas:
     * INICIO_MASCARA + filas*columnas enteros. `avanzando` dice si el carro está avanzando (solo entonces el modelo aprende)
     * y `ahoraMs` es un reloj en milisegundos. Solo se llama desde el hilo de la cámara.
     */
    external fun analizarConfig(rgb: ByteArray, ancho: Int, alto: Int, config: IntArray, avanzando: Boolean, ahoraMs: Long): IntArray

    /** Empieza a aprender el piso: desde el siguiente cuadro cada cuadro analizado se suma (el carro debe estar QUIETO). Solo desde el hilo de la cámara. */
    /**
     * Igual que analizarConfig pero con las CELDAS ya promediadas por la cámara del carro (modo de video celdas): `celdas` trae columnas * filas * 3 bytes (R, G, B de cada celda,
     * fila por fila). El resultado es el mismo que daría la imagen completa. «Aprender piso» no funciona con este modo.
     */
    external fun analizarCeldasConfig(celdas: ByteArray, columnas: Int, filas: Int, config: IntArray, avanzando: Boolean, ahoraMs: Long): IntArray

    external fun aprenderPisoIniciar()

    /** Registra una muestra del láser (ToF) durante aprenderPiso (~1 s) para tolerar lecturas inválidas aisladas. Solo desde el hilo de la cámara. */
    external fun aprenderPisoMuestraTof(tofDisponible: Int, tofVivo: Int, tofValido: Int, tofMm: Int, tofEdadMs: Int)

    /** Termina de aprender el piso con lo acumulado y deja ese modelo (23 enteros, posiciones APR_*). Solo desde el hilo de la cámara. */
    external fun aprenderPisoTerminar(config: IntArray): IntArray

    /** Termina de aprender el piso consultando la lectura del láser (ToF) como segunda opinión (25 enteros, posiciones APR_*). Solo desde el hilo de la cámara. */
    external fun aprenderPisoTerminarConTof(config: IntArray, tofDisponible: Int, tofVivo: Int, tofValido: Int, tofMm: Int, tofEdadMs: Int): IntArray

    /** Mensaje en español generado por el núcleo al terminar aprenderPiso. Solo desde el hilo de la cámara. */
    external fun aprenderPisoMensaje(): String

    /** Olvida el piso aprendido: el siguiente cuadro vuelve a aprender los colores del piso desde la franja de referencia. */
    external fun reiniciarModelo()

    /** Configuración por defecto del código en C (10 enteros). */
    external fun configDefecto(): IntArray

    // ── «Calibrar visión»: la máscara de artefactos fijos de la imagen (mascara_vision.h) ──

    /** Pone la máscara (25 cifras hexadecimales; "" = sin máscara): las celdas enmascaradas se ignoran en la detección. Devuelve 0 o un código de error (-3 = texto malo). */
    external fun ponerMascara(hex: String): Int

    /** Enciende o apaga la máscara sin borrarla (se apaga mientras se calibra la visión). */
    external fun activarMascara(activa: Boolean)

    /** Suma un cuadro (el detalle de analizarConfig) a un lugar: `lugar` es un IntArray(ENTEROS_LUGAR) = [cuadros, marcas de las 100 celdas gruesas]. Devuelve 0 o un código. */
    external fun mascaraLugarCuadro(lugar: IntArray, detalle: IntArray): Int

    /** Calcula la máscara con los tres lugares: la primera línea es «OK <hex> <enmascaradas> <sospechosa>» (o «ERROR <código>») y el resto el informe en español (números, sin imagen). */
    external fun mascaraCalcular(lugar1: IntArray, lugar2: IntArray, lugar3: IntArray): String

    /** Autónomo v2: enciende o apaga la telemetría NUMÉRICA de la visión (la pide la ruta en curso para su caja negra). */
    external fun telemetriaActiva(activa: Boolean)

    /** Autónomo v2: la línea «VTEL ...» del último cuadro analizado (histograma de distancias al piso, brillo, celdas por zona y fila; solo números), o "" si no hay
     *  una nueva desde la última vez que se pidió. */
    external fun telemetria(): String

    const val ENTEROS_LUGAR = 101
}
