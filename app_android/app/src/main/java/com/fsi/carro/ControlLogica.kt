/*
 * ControlLogica.kt — La "cabeza" del control: qué comando enviar y cuándo. Sin pantalla.
 *
 * GUÍA DE LECTURA
 *  1. Los tiempos son los mismos que usa la página web del carro (pagina.h):
 *       - mientras un botón está presionado se repite su comando cada 250 ms (heartbeat),
 *         porque el carro frena solo si pasan 1000 ms sin comandos;
 *       - al soltar se envía STOP;
 *       - PING cada 800 ms para mantener viva la conexión.
 *  2. presionar() / soltar() / parar() son lo que llama la pantalla.
 *  3. iniciar() abre la conexión; detener() (la pantalla pasa a segundo plano) envía STOP y cierra.
 *  4. Si la conexión se cae, se reintenta cada 2 s. Al caerse se deja de repetir el comando:
 *     para volver a mover el carro hay que soltar y volver a presionar (más seguro).
 *  4b. PERFILES DE VELOCIDAD: el carro tiene el perfil MANUAL (255) y el AUTO (210). Al abrir o reabrir la conexión el carro siempre queda en
 *     AUTO, así que esta clase manda el perfil que la pantalla quiere (perfilDeseado) en cuanto se abre el WebSocket y lo repite cada ~3 s
 *     (repetirlo en el mismo perfil no frena nada; si el carro volvió a AUTO por el watchdog, así se repone). El carro contesta ACK_MANUAL o
 *     ACK_AUTO: perfilConfirmado. confirmarPerfil() lo pide y espera el ACK (las rutas no arrancan sin él). Un carro con el firmware viejo
 *     no contesta: perfilConfirmado queda en null y las rutas se niegan a arrancar.
 *  4c. BALANCE DE LOS LADOS (recta): el carro guarda en su memoria un factor del lado izquierdo por perfil. Al abrir la conexión esta clase manda los que la app tiene
 *     guardados (proveedorBalances) y enviarBalance() manda uno y espera su ACK_BAL_AUTO:NNN / ACK_BAL_MANUAL:NNN (o NAK_BAL). Un carro con el firmware viejo no
 *     contesta: el aviso sale en false. Ver docs/perfiles_velocidad.md.
 *  4d. GIROSCOPIO Y LÁSER (J11, docs/sensores.md): al abrir la conexión se manda CAPS? y se lee CAPS:IMU=<0|1>,TOF=<0|1> (lo que el firmware dice que funciona; sin respuesta = firmware viejo = sin sensores,
 *     todo como antes). Los interruptores usarGiroscopio / usarSensorDistancia (los pone la pantalla de Calibración) valen solo si el firmware dijo que el sensor funciona (giroscopioActivo / laserActivo).
 *     El firmware manda SENS:<ángulo x10>,<mm>,<banderas> cada 100 ms con la app conectada y perfil AUTO, GIRO_OK / GIRO_TIMEOUT / GIRO_ERROR al terminar un giro por ángulo y TOF_PARO:<mm> cuando el láser
 *     lo frena; aquí se leen y se avisan por alSens / alGiro / alTofParo. girar() manda GIRAR:<grados> (positivo = izquierda); un giro por ángulo NO se repite como heartbeat: el firmware lo hace solo.
 *  4e. J16: TOF_PARO también corta el heartbeat de un FORWARD (si no, el siguiente lo arrancaría otra vez contra el obstáculo). RUMBO:ON/OFF/<n> y RUMBO? solo se mandan si CAPS
 *     dijo RUMBO=1. El firmware nuevo avisa WD:<n> cuando su watchdog lo frenó (alWatchdog): la ruta se detiene, porque el navegador seguiría contando un avance que no ocurrió.
 *  5. La latencia es el tiempo entre enviar PING y recibir PONG (el firmware actual contesta PONG; uno muy viejo no contestaba y se veía "—").
 *  Todo ocurre en el hilo principal (los avisos del Enlace ya llegan ahí).
 */
package com.fsi.carro

import android.os.Handler
import android.os.Looper
import android.util.Log

class ControlLogica(
    private val enlace: Enlace,
    private val alCambiar: () -> Unit   // la pantalla se redibuja cuando cambia el estado
) : EscuchaEnlace {

    companion object {
        const val HEARTBEAT_MS = 250L
        const val PING_MS = 800L
        const val REINTENTO_MS = 2000L
        const val CORTAR_HEARTBEAT_EN_TOF_PARO = true   // J16; false = como antes (el siguiente heartbeat volvía a arrancar el FORWARD contra el obstáculo)
    }

    enum class Conexion { DESCONECTADO, CONECTADO, RECONECTANDO }

    /** Perfil de velocidad del carro: MANUAL (255, para los botones) y AUTO (210, para rutas y calibración). */
    enum class Perfil(val comando: String, val ack: String, val texto: String) {
        MANUAL("MODO_MANUAL", "ACK_MANUAL", "MANUAL (255)"),
        AUTO("MODO_AUTO", "ACK_AUTO", "AUTO (210)")
    }

    var conexion = Conexion.DESCONECTADO
        private set
    var latenciaMs: Long? = null   // null = todavía no hay medición
        private set

    /** El perfil que la pantalla quiere. Por defecto AUTO (el seguro); las pantallas piden su perfil (Manual = MANUAL). Se manda al abrir la conexión. */
    var perfilDeseado = Perfil.AUTO
    /** El último perfil que el carro CONFIRMÓ con ACK_MANUAL / ACK_AUTO (null = todavía no confirmó nada en esta conexión). */
    var perfilConfirmado: Perfil? = null
        private set

    /** true mientras hay un botón de movimiento sostenido o una orden automática distinta de STOP (la cabecera muestra el PARO y la pantalla no se apaga). */
    val moviendo: Boolean get() = comandoActivo != null || girandoPorAngulo

    /** El comando que se está repitiendo ahora (null = ninguno). */
    val comandoEnMarcha: String? get() = comandoActivo

    /** Quién dice qué balances (milésimas) hay que mandarle al carro al abrir la conexión: [AUTO, MANUAL]; un 0 = no mandar ese. Lo pone SesionCarro con lo guardado en el teléfono. */
    var proveedorBalances: (() -> IntArray)? = null

    /** El último balance que el carro CONFIRMÓ por perfil: [AUTO, MANUAL] (0 = ninguno en esta conexión). */
    val balanceConfirmado = IntArray(2)

    /** Si no es null, se llama con cada medida de PONG (ms): la usa el registro MANUAL_VIDEO y la prueba de latencia con y sin video. */
    var alPong: ((Long) -> Unit)? = null

    // ── Sensores (J11) ──

    /** Lo que el firmware dijo que funciona (CAPS:IMU=,TOF=); null = no ha contestado (firmware viejo o conexión recién abierta). */
    var capsGiroscopio: Boolean? = null
        private set
    var capsLaser: Boolean? = null
        private set

    /** Reintentos de inicio del láser desde que se encendió el carro (CAPS:...,TOFR=n); 0 si todo arrancó a la primera. */
    var tofReintentos = 0
        private set

    /** Historial de los últimos arranques (ARR?): cuántos hay anotados, en cuántos el láser necesitó reintentos y los reintentos de cada uno (hexadecimal, el más nuevo a la derecha). */
    var arranquesAnotados = 0
        private set
    var arranquesConReintentos = 0
        private set
    var arranquesDetalle = ""
        private set

    /** true si el láser necesitó reintentos en más de 1 de cada 5 arranques (cableado, XSHUT o pull-ups). */
    val laserArrancaMal: Boolean get() = arranquesAnotados >= 3 && arranquesConReintentos * 5 > arranquesAnotados

    var imuReintentos = 0
        private set
    var imuMotivo = 0
        private set
    var imuEstado = 0
        private set
    var imuArranquesAnotados = 0
        private set
    var imuArranquesConReintentos = 0
        private set
    var versionFirmware = "sin versión (firmware anterior)"
        private set
    var autoridadLaser = true   // J14: el dueño decidió dejar siempre encendida la Autoridad del láser

    /** Los interruptores de la app (Calibración → Sensores). Encendidos por defecto; solo valen si el firmware avisa que el sensor funciona. */
    var usarGiroscopio = true
    var usarSensorDistancia = true

    /** true si los giros de la ruta deben ir por ángulo medido: interruptor encendido Y el firmware dice que el giroscopio funciona. */
    val giroscopioActivo: Boolean get() = usarGiroscopio && capsGiroscopio == true

    /** true si se hace caso al láser (TOF_PARO y confirmación de la cámara): interruptor encendido Y el firmware dice que el láser funciona. */
    val laserActivo: Boolean get() = usarSensorDistancia && capsLaser == true

    /** J16: el firmware dijo RUMBO=1 en CAPS (sabe sostener el rumbo al avanzar); null = no ha contestado; false = firmware anterior (no se le manda nada de RUMBO: lo guardaría como comando). */
    var capsRumbo: Boolean? = null
        private set

    /** J16: interruptor «Sostener el rumbo al avanzar» (pantalla Sensores). Encendido por defecto; solo vale con el giroscopio activo y un firmware que lo entienda. */
    var usarRumbo = true

    /** J16: true si la ruta debe pedirle al firmware que sostenga el rumbo (RUMBO:ON y objetivos RUMBO:<n>). */
    val rumboActivo: Boolean get() = usarRumbo && capsRumbo == true && giroscopioActivo

    /** Lo último que dijo SENS: ángulo del giroscopio en décimas de grado, distancia del láser en mm y las banderas (1 IMU lista, 2 láser vivo, 4 medida válida, 8 IMU calibrando, 16 giro en curso). */
    private val candadoTof = Any()
    var anguloX10 = 0
        private set
    var distanciaMm = 0
        private set
    var banderasSens = 0
        private set
    var ultimoSensMs = 0L
        private set

    /** Instantánea segura entre hilos de la última lectura del láser (ToF): [disponible, vivo, valido, mm, edadMs]. */
    fun lecturaTofActual(ahoraMs: Long = android.os.SystemClock.elapsedRealtime()): IntArray = synchronized(candadoTof) {
        val disponible = if (laserActivo) 1 else 0
        val vivo = if (banderasSens and 2 != 0) 1 else 0
        val valido = if (banderasSens and 4 != 0) 1 else 0
        val edadMs = if (ultimoSensMs > 0L && ahoraMs >= ultimoSensMs) {
            (ahoraMs - ultimoSensMs).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
        } else {
            Int.MAX_VALUE
        }
        intArrayOf(disponible, vivo, valido, distanciaMm, edadMs)
    }

    /** El sesgo del giroscopio (centésimas de grado/s) que dijo IMU_CAL_OK o IMU?; null = no se sabe. */
    var sesgoX100: Int? = null
        private set

    /** Texto de la última respuesta de un giro por ángulo o de la recalibración (para la pantalla de sensores). */
    var ultimoAvisoSensores = ""
        private set

    /** true entre el GIRAR y su respuesta: el carro se está moviendo aunque no haya un botón presionado. */
    var girandoPorAngulo = false
        private set

    /** Avisos de los sensores: SENS (ángulo x10, mm, banderas), respuesta de un giro (código NavegadorNativa.GIRO_*, objetivo en grados, real x10 con signo del firmware, ms) y TOF_PARO (mm). */
    var alSens: ((Int, Int, Int) -> Unit)? = null
    var alGiro: ((Int, Int, Int, Int, Int) -> Unit)? = null
    var alTofParo: ((Int) -> Unit)? = null

    /** La respuesta a IMU?: el ángulo del giroscopio en décimas de grado (POSITIVO = izquierda). */
    var alImu: ((Int) -> Unit)? = null

    /** J16: el watchdog del carro lo frenó porque no le llegaron comandos en 1 s (WD:<n>, n = cuántas veces desde que se encendió). Un firmware anterior no lo avisa. */
    var alWatchdog: ((Int) -> Unit)? = null

    /** J16: la última respuesta a RUMBO? ya leída (encendido, en marcha, objetivo x10, corrección en milésimas, corrección aprendida); "" si no hubo. Solo para el registro y la pantalla de Sensores. */
    var ultimoRumbo = ""
        private set

    /** J16: la corrección de escala del giroscopio que tiene el firmware (IMUS=<ppm> en CAPS); null = el firmware no la entiende (no se le manda IMU_ESCALA). */
    var escalaImuPpm: Int? = null
        private set
    private var escalaEsperada: Int? = null
    private var alConfirmarEscala: ((Boolean) -> Unit)? = null
    private val tareaTiempoEscala = Runnable { terminarEscala(false) }

    /** Tope opcional de potencia para avance recto en AUTO (0 = sin tope adicional, 80..210; null = sin confirmar aún). */
    var topeAutoConfirmado: Int? = null
        private set
    private var topeAutoEsperado: Int? = null
    private var alConfirmarTopeAuto: ((Boolean) -> Unit)? = null
    private val tareaTiempoTopeAuto = Runnable { terminarTopeAuto(false) }

    /** Cuánto lleva la conexión sin abrirse desde el último intento, en ms (0 si está conectada o sin intentar). Sirve para decidir cuándo avisar al usuario. */
    val msSinConexion: Long get() = if (conexion == Conexion.CONECTADO || sinConexionDesdeMs == 0L) 0L else android.os.SystemClock.elapsedRealtime() - sinConexionDesdeMs
    private var sinConexionDesdeMs = 0L

    private val manejador = Handler(Looper.getMainLooper())
    private var url = ""
    private var activo = false              // true entre iniciar() y detener()
    private var comandoActivo: String? = null   // el botón que se mantiene presionado
    private var pingEnviadoNs = 0L
    private var esperandoPong = false
    // Medida STOP → respuesta del carro (prueba de obstáculos): se cuentan los PING enviados y los PONG recibidos; el PONG del PING que
    // sale justo después del STOP es el que cierra la medida (los anteriores todavía en camino no cuentan).
    private var pingsEnviados = 0
    private var pongsRecibidos = 0
    private var pongObjetivo = 0
    private var stopEnviadoNs = 0L
    private var alRespuestaStop: ((Long) -> Unit)? = null
    private var pingsDesdePerfil = 0
    private var confirmacionPerfil: Perfil? = null            // perfil cuyo ACK se está esperando (confirmarPerfil)
    private var alConfirmarPerfil: ((Boolean) -> Unit)? = null
    private val tareaTiempoPerfil = Runnable { terminarConfirmacion(false) }
    private var balanceEsperado: Pair<Perfil, Int>? = null    // el balance cuyo ACK se está esperando (enviarBalance)
    private var alConfirmarBalance: ((Boolean) -> Unit)? = null
    private val tareaTiempoBalance = Runnable { terminarBalance(false) }

    // ── Temporizadores ────────────────────────────────────────────────────

    /** Repite el comando del botón presionado cada 250 ms. */
    private val tareaHeartbeat = object : Runnable {
        override fun run() {
            val comando = comandoActivo ?: return
            enviar(comando)
            manejador.postDelayed(this, HEARTBEAT_MS)
        }
    }

    /** Envía PING cada 800 ms mientras haya conexión. */
    private val tareaPing = object : Runnable {
        override fun run() {
            if (conexion == Conexion.CONECTADO) {
                pingEnviadoNs = System.nanoTime()
                esperandoPong = true
                pingsEnviados++
                enviar("PING")
                if (++pingsDesdePerfil % 4 == 0) {
                    enviar(perfilDeseado.comando)   // cada 4 PING (3.2 s) se repone el perfil por si el carro volvió a AUTO por el watchdog
                }
            }
            manejador.postDelayed(this, PING_MS)
        }
    }

    /** Vuelve a conectar (se programa 2 s después de una caída). */
    private val tareaReintento = Runnable {
        if (activo) {
            Log.i(EnlaceOkHttp.ETIQUETA, "reintentando conexión")
            enlace.conectar(url)
        }
    }

    // ── Lo que llama la pantalla ──────────────────────────────────────────

    /** Abre (o reabre) la conexión con la dirección dada. */
    fun iniciar(direccion: String) {
        detenerTemporizadores()
        enlace.escucha = this
        url = direccion
        activo = true
        sinConexionDesdeMs = android.os.SystemClock.elapsedRealtime()   // desde ahora se cuenta cuánto tarda en conectar
        cambiarEstado(Conexion.DESCONECTADO)
        enlace.conectar(url)
    }

    /** La pantalla pasa a segundo plano: STOP y cierre de la conexión. */
    fun detener() {
        if (activo) {
            Log.i(EnlaceOkHttp.ETIQUETA, "pausa: STOP y cierre de la conexión")
            enviar("STOP")
        }
        activo = false
        detenerTemporizadores()
        comandoActivo = null
        enlace.cerrar()
        latenciaMs = null
        sinConexionDesdeMs = 0L   // ya no se está intentando conectar
        cambiarEstado(Conexion.DESCONECTADO)
    }

    /** Un botón de movimiento se presionó: enviar su comando ya y repetirlo cada 250 ms. */
    fun presionar(comando: String) {
        comandoActivo = comando
        enviar(comando)
        manejador.removeCallbacks(tareaHeartbeat)
        manejador.postDelayed(tareaHeartbeat, HEARTBEAT_MS)
    }

    /** Se soltó un botón: si era el que estaba activo, parar. (Soltar otro botón no hace nada.) */
    fun soltar(comando: String) {
        if (comandoActivo == comando) {
            parar()
        }
    }

    /**
     * Orden del modo semiautónomo (ModoSemiautonomo): se llama solo cuando el comando CAMBIA.
     * STOP se envía al instante y deja de repetirse; cualquier otro se envía al instante y se
     * repite cada 250 ms (heartbeat), igual que si se mantuviera presionado un botón.
     */
    fun ordenAutomatica(comando: String) {
        if (comando == "STOP") {
            parar()
        } else {
            presionar(comando)
        }
    }

    /**
     * Como parar(), pero justo después del STOP manda un PING y, cuando vuelve su PONG (el carro ya procesó el STOP porque los mensajes
     * llegan en orden), avisa con los ms que pasaron desde que salió el STOP. Lo usa la prueba de obstáculos.
     */
    fun pararConRespuesta(alRespuesta: (Long) -> Unit) {
        stopEnviadoNs = System.nanoTime()
        parar()
        pingEnviadoNs = System.nanoTime()
        esperandoPong = true
        pingsEnviados++
        pongObjetivo = pingsEnviados
        alRespuestaStop = alRespuesta
        enviar("PING")
    }

    /** Cambia el perfil que se quiere y lo manda ya si hay conexión (sin esperar la respuesta). */
    fun pedirPerfil(perfil: Perfil) {
        perfilDeseado = perfil
        if (conexion == Conexion.CONECTADO) {
            enviar(perfil.comando)
        }
    }

    /**
     * Pide el perfil y espera su ACK hasta `esperaMs` ms; avisa true si el carro lo confirmó y false si no (sin conexión, la conexión se cayó
     * o no contestó a tiempo). Las rutas lo usan para no arrancar sin saber en qué velocidad está el carro.
     */
    fun confirmarPerfil(perfil: Perfil, esperaMs: Long, alTerminar: (Boolean) -> Unit) {
        terminarConfirmacion(false)   // una petición anterior que siguiera esperando termina en "no"
        perfilDeseado = perfil
        if (conexion != Conexion.CONECTADO) {
            alTerminar(false)
            return
        }
        confirmacionPerfil = perfil
        alConfirmarPerfil = alTerminar
        manejador.postDelayed(tareaTiempoPerfil, esperaMs)
        enviar(perfil.comando)
    }

    /** Deja de esperar el ACK de confirmarPerfil sin avisar (la ruta se canceló mientras esperaba). */
    fun cancelarConfirmacion() {
        manejador.removeCallbacks(tareaTiempoPerfil)
        confirmacionPerfil = null
        alConfirmarPerfil = null
    }

    private fun terminarConfirmacion(exito: Boolean) {
        manejador.removeCallbacks(tareaTiempoPerfil)
        val aviso = alConfirmarPerfil
        confirmacionPerfil = null
        alConfirmarPerfil = null
        aviso?.invoke(exito)
    }

    /**
     * Le manda al carro el balance (factor del lado izquierdo, 800 a 1000) de un perfil y espera su ACK hasta `esperaMs` ms: avisa true si el carro lo confirmó con ese
     * mismo valor y false si no (sin conexión, NAK_BAL, firmware viejo que no contesta o se acabó el tiempo).
     */
    fun enviarBalance(perfil: Perfil, milesimas: Int, esperaMs: Long, alTerminar: (Boolean) -> Unit) {
        terminarBalance(false)
        if (conexion != Conexion.CONECTADO) {
            alTerminar(false)
            return
        }
        balanceEsperado = Pair(perfil, milesimas)
        alConfirmarBalance = alTerminar
        manejador.postDelayed(tareaTiempoBalance, esperaMs)
        enviar("BAL_${perfil.name}:$milesimas")
    }

    private fun terminarBalance(exito: Boolean) {
        manejador.removeCallbacks(tareaTiempoBalance)
        val aviso = alConfirmarBalance
        balanceEsperado = null
        alConfirmarBalance = null
        aviso?.invoke(exito)
    }

    /**
     * J16: le manda al carro la corrección de escala del giroscopio (IMU_ESCALA:<ppm>, de -50000 a 50000) y espera su ACK hasta `esperaMs` ms: avisa true si el carro la
     * confirmó con ese mismo valor (la guarda en su memoria) y false si no (sin conexión, firmware sin IMUS en CAPS, NAK_IMU_ESCALA con el carro en marcha, o se acabó el tiempo).
     */
    fun enviarEscalaImu(ppm: Int, esperaMs: Long, alTerminar: (Boolean) -> Unit) {
        terminarEscala(false)
        if (conexion != Conexion.CONECTADO || escalaImuPpm == null) {
            alTerminar(false)
            return
        }
        escalaEsperada = ppm
        alConfirmarEscala = alTerminar
        manejador.postDelayed(tareaTiempoEscala, esperaMs)
        enviar("IMU_ESCALA:$ppm")
    }

    private fun terminarEscala(exito: Boolean) {
        manejador.removeCallbacks(tareaTiempoEscala)
        val aviso = alConfirmarEscala
        escalaEsperada = null
        alConfirmarEscala = null
        aviso?.invoke(exito)
    }

    /** Fija un tope opcional (80..210, o 0 para quitarlo) solo para el avance recto del perfil AUTO. */
    fun enviarTopeAuto(pwm: Int, esperaMs: Long = 1000L, alTerminar: ((Boolean) -> Unit)? = null) {
        terminarTopeAuto(false)
        if (conexion != Conexion.CONECTADO) {
            alTerminar?.invoke(false)
            return
        }
        topeAutoEsperado = pwm
        alConfirmarTopeAuto = alTerminar
        manejador.postDelayed(tareaTiempoTopeAuto, esperaMs)
        enviar("TOPE_AUTO:$pwm")
    }

    /** Quita cualquier tope de avance AUTO (vuelve a TOPE_AUTO:0). */
    fun quitarTopeAuto() {
        terminarTopeAuto(false)
        topeAutoConfirmado = 0
        if (conexion == Conexion.CONECTADO) {
            enviar("TOPE_AUTO:0")
        }
    }

    private fun terminarTopeAuto(exito: Boolean) {
        manejador.removeCallbacks(tareaTiempoTopeAuto)
        val aviso = alConfirmarTopeAuto
        topeAutoEsperado = null
        alConfirmarTopeAuto = null
        aviso?.invoke(exito)
    }

    /** Pide un giro por ángulo MEDIDO: positivo = izquierda, de 5 a 200 grados. El firmware lo hace solo (no hay heartbeat) y contesta GIRO_OK / GIRO_TIMEOUT / GIRO_ERROR. */
    fun girar(gradosIzquierdaPositivo: Int) {
        manejador.removeCallbacks(tareaHeartbeat)
        comandoActivo = null
        girandoPorAngulo = true
        enviar("GIRAR:$gradosIzquierdaPositivo")
        alCambiar()
    }

    /** Recalibra el sesgo del giroscopio (IMU_CAL): solo con el carro quieto. El resultado llega en ultimoAvisoSensores. */
    fun recalibrarGiroscopio() {
        ultimoAvisoSensores = "Recalibrando el giroscopio (2.5 s, no muevas el carro)…"
        enviar("IMU_CAL")
        alCambiar()
    }

    /** Pregunta el ángulo del giroscopio ahora (IMU?): el navegador lo usa cuando se pierde la respuesta de un giro por ángulo. */
    fun pedirImu() {
        enviar("IMU?")
    }

    /** J16: enciende o apaga el rumbo sostenido en el firmware. Solo si el firmware lo anunció (un firmware anterior guardaría el texto como comando y dejaría de ver el FORWARD). */
    fun rumbo(encendido: Boolean) {
        if (capsRumbo == true) {
            enviar(if (encendido) "RUMBO:ON" else "RUMBO:OFF")
        }
    }

    /** J16: el rumbo que el firmware debe sostener en el avance en curso (décimas de grado, POSITIVO = izquierda, el ángulo de SENS). */
    fun rumboObjetivo(objetivoX10: Int) {
        if (capsRumbo == true) {
            enviar("RUMBO:$objetivoX10")
        }
    }

    /** J16: pregunta el estado del rumbo sostenido (RUMBO?); la respuesta queda en SENS_DIAG y en ultimoRumbo. Sirve para ver en las pruebas cuánto corrigió el firmware. */
    fun pedirRumbo() {
        if (capsRumbo == true) {
            enviar("RUMBO?")
        }
    }

    /** Pone el ángulo del giroscopio en cero (IMU_CERO). */
    fun ponerAnguloCero() {
        enviar("IMU_CERO")
    }

    /** Pregunta qué sensores funcionan (CAPS?), y le dice al firmware si hay que hacer caso al láser (TOF_USO). */
    fun pedirCapacidades() {
        enviar("CAPS?")
        enviar("ARR?")
        enviar("TOF_USO:${if (usarSensorDistancia) 1 else 0}")
    }

    /** Dejar de repetir el comando y enviar STOP. */
    fun parar() {
        comandoActivo = null
        girandoPorAngulo = false
        manejador.removeCallbacks(tareaHeartbeat)
        enviar("STOP")
    }

    // ── Lo que avisa el Enlace ────────────────────────────────────────────

    override fun alAbrir() {
        Log.i(EnlaceOkHttp.ETIQUETA, "conexión abierta")
        manejador.removeCallbacks(tareaReintento)
        esperandoPong = false
        pingsEnviados = 0
        pongsRecibidos = 0
        pongObjetivo = 0
        alRespuestaStop = null
        perfilConfirmado = null          // el carro vuelve a AUTO al conectarse: hasta su ACK no se sabe en qué perfil está
        pingsDesdePerfil = 0
        cambiarEstado(Conexion.CONECTADO)
        enviar(perfilDeseado.comando)    // el perfil que se quiere, antes que cualquier otro comando
        capsGiroscopio = null            // los sensores se vuelven a preguntar en cada conexión (un firmware viejo no contesta = sin sensores)
        capsLaser = null
        capsRumbo = null
        synchronized(candadoTof) {
            distanciaMm = 0
            banderasSens = 0
            ultimoSensMs = 0L
        }
        ultimoRumbo = ""
        escalaImuPpm = null
        topeAutoConfirmado = null
        girandoPorAngulo = false
        pedirCapacidades()
        balanceConfirmado[0] = 0
        balanceConfirmado[1] = 0
        proveedorBalances?.invoke()?.let { b ->   // el balance de los lados que la app tiene guardado (el carro también lo guarda; esto lo deja igual en los dos)
            if (b.size >= 2 && b[0] > 0) {
                enviar("BAL_AUTO:${b[0]}")
            }
            if (b.size >= 2 && b[1] > 0) {
                enviar("BAL_MANUAL:${b[1]}")
            }
        }
        manejador.removeCallbacks(tareaPing)
        manejador.post(tareaPing)   // primer PING ya, luego cada 800 ms
    }

    override fun alMensaje(texto: String) {
        if (texto == Perfil.MANUAL.ack || texto == Perfil.AUTO.ack) {
            val perfil = if (texto == Perfil.MANUAL.ack) Perfil.MANUAL else Perfil.AUTO
            perfilConfirmado = perfil
            Log.i(EnlaceOkHttp.ETIQUETA, "perfil confirmado por el carro: ${perfil.texto}")
            if (confirmacionPerfil == perfil) {
                terminarConfirmacion(true)
            }
            alCambiar()
        }
        if (texto.startsWith("ACK_BAL_AUTO:") || texto.startsWith("ACK_BAL_MANUAL:")) {
            val perfil = if (texto.startsWith("ACK_BAL_AUTO:")) Perfil.AUTO else Perfil.MANUAL
            val valor = texto.substringAfter(':').toIntOrNull() ?: 0
            balanceConfirmado[if (perfil == Perfil.AUTO) 0 else 1] = valor
            Log.i(EnlaceOkHttp.ETIQUETA, "balance confirmado por el carro: ${perfil.name} $valor")
            if (balanceEsperado == Pair(perfil, valor)) {
                terminarBalance(true)
            }
            alCambiar()
        }
        if (texto == "NAK_BAL") {
            Log.w(EnlaceOkHttp.ETIQUETA, "el carro rechazó el balance (NAK_BAL)")
            terminarBalance(false)
        }
        alMensajeSensores(texto)
        if (texto == "PONG") {
            pongsRecibidos++
            val aviso = alRespuestaStop
            if (aviso != null && pongsRecibidos >= pongObjetivo) {
                alRespuestaStop = null
                aviso(Math.round((System.nanoTime() - stopEnviadoNs) / 1.0e6))
            }
        }
        if (texto == "PONG" && esperandoPong) {
            esperandoPong = false
            latenciaMs = Math.round((System.nanoTime() - pingEnviadoNs) / 1.0e6)
            Log.i(EnlaceOkHttp.ETIQUETA, "latencia_ms=$latenciaMs")
            alPong?.invoke(latenciaMs!!)
            alCambiar()
        }
    }

    override fun alCerrar() {
        manejador.removeCallbacks(tareaPing)
        manejador.removeCallbacks(tareaHeartbeat)
        comandoActivo = null
        girandoPorAngulo = false
        capsGiroscopio = null
        capsLaser = null
        capsRumbo = null
        synchronized(candadoTof) {
            distanciaMm = 0
            banderasSens = 0
            ultimoSensMs = 0L
        }
        escalaImuPpm = null
        topeAutoConfirmado = null
        esperandoPong = false
        latenciaMs = null
        perfilConfirmado = null
        terminarConfirmacion(false)
        terminarBalance(false)
        terminarEscala(false)
        terminarTopeAuto(false)
        if (activo) {
            Log.i(EnlaceOkHttp.ETIQUETA, "conexión perdida: se reintenta en ${REINTENTO_MS / 1000} s")
            cambiarEstado(Conexion.RECONECTANDO)
            manejador.removeCallbacks(tareaReintento)
            manejador.postDelayed(tareaReintento, REINTENTO_MS)
        } else {
            cambiarEstado(Conexion.DESCONECTADO)
        }
    }

    /** Lee los mensajes de los sensores (J11): CAPS, SENS, GIRO_*, TOF_PARO, IMU_CAL_*, IMU. Lo que no entiende lo ignora. */
    private fun alMensajeSensores(texto: String) {
        try {
            when {
                texto.startsWith("SENS:") -> {
                    val p = texto.substring(5).split(",")
                    if (p.size == 3) {
                        val ang = p[0].toInt()
                        val mm = p[1].toInt()
                        val bs = p[2].toInt()
                        val ahora = android.os.SystemClock.elapsedRealtime()
                        synchronized(candadoTof) {
                            anguloX10 = ang
                            distanciaMm = mm
                            banderasSens = bs
                            ultimoSensMs = ahora
                        }
                        alSens?.invoke(ang, mm, bs)
                        alCambiar()
                    }
                }
                texto.startsWith("CAPS:") -> {
                    val imu = texto.contains("IMU=1")
                    val tof = texto.contains("TOF=1")
                    capsGiroscopio = imu
                    capsLaser = tof
                    capsRumbo = texto.contains("RUMBO=1")   // J16: firmware que sabe sostener el rumbo al avanzar
                    escalaImuPpm = Regex("IMUS=(-?\\d+)").find(texto)?.groupValues?.get(1)?.toIntOrNull()   // J16: firmware que entiende IMU_ESCALA (y la que usa)
                    tofReintentos = Regex("TOFR=(\\d+)").find(texto)?.groupValues?.get(1)?.toIntOrNull() ?: 0
                    imuReintentos = Regex("IMUR=(\\d+)").find(texto)?.groupValues?.get(1)?.toIntOrNull() ?: 0
                    imuMotivo = Regex("IMUM=(\\d+)").find(texto)?.groupValues?.get(1)?.toIntOrNull() ?: 0
                    imuEstado = Regex("IMUE=(\\d+)").find(texto)?.groupValues?.get(1)?.toIntOrNull() ?: 0
                    versionFirmware = texto.substringAfter("FW:", "").takeIf { it.isNotEmpty() }?.let { "FW:$it" } ?: "sin versión (firmware anterior)"
                    enviar("ARR?")   // actualiza el historial también tras un reintento en esta sesión
                    enviar("ANT?")   // deja las anticipaciones en SENS_DIAG para las pruebas sin USB del carro
                    Log.i("SENS_DIAG", texto)
                    Log.i("SENS_DIAG", "capacidades del firmware: giroscopio=$imu laser=$tof (interruptores: giroscopio=$usarGiroscopio laser=$usarSensorDistancia)")
                    alCambiar()
                }
                texto.startsWith("GIRO_OK:") || texto.startsWith("GIRO_TIMEOUT:") || texto.startsWith("GIRO_ERROR:") -> {
                    val codigo: Int
                    val numeros: List<String>
                    when {
                        texto.startsWith("GIRO_OK:") -> { codigo = NavegadorNativa.GIRO_OK; numeros = texto.substring(8).split(":") }
                        texto.startsWith("GIRO_TIMEOUT:") -> { codigo = NavegadorNativa.GIRO_TIMEOUT; numeros = texto.substring(13).split(":") }
                        else -> {
                            val resto = texto.substring(11).split(":")   // motivo[:objetivo:real:ms]
                            codigo = when {
                                resto.size >= 4 -> NavegadorNativa.GIRO_ERROR_CON_DATOS
                                resto.firstOrNull() == "ocupado" -> NavegadorNativa.GIRO_ERROR_OCUPADO
                                else -> NavegadorNativa.GIRO_ERROR_SIN_DATOS
                            }
                            numeros = if (resto.size >= 4) resto.drop(1) else emptyList()
                        }
                    }
                    val objetivo = numeros.getOrNull(0)?.toIntOrNull() ?: 0
                    val real = numeros.getOrNull(1)?.toIntOrNull() ?: 0
                    val ms = numeros.getOrNull(2)?.toIntOrNull() ?: 0
                    val ant = numeros.getOrNull(3)?.toIntOrNull() ?: 0
                    girandoPorAngulo = false
                    ultimoAvisoSensores = "Giro pedido ${objetivo}°, medido ${real / 10.0}° en $ms ms (ant $ant ms)" + if (codigo == NavegadorNativa.GIRO_OK) "" else " ($texto)"
                    Log.i("SENS_DIAG", "firmware: $texto")
                    alGiro?.invoke(codigo, objetivo, real, ms, ant)
                    alCambiar()
                }
                texto.startsWith("TOF_PARO:") -> {
                    val mm = texto.substring(9).toIntOrNull() ?: 0
                    Log.i("SENS_DIAG", "TOF_PARO: el laser freno el carro con algo a $mm mm")
                    // J16: el firmware ya frenó. Si se siguiera repitiendo el FORWARD, el siguiente heartbeat lo arrancaría otra vez contra el obstáculo (y el láser
                    // lo frenaría de nuevo: tirones). Se deja de repetir; para volver a avanzar hay que mandar el comando otra vez (el navegador o el botón).
                    if (CORTAR_HEARTBEAT_EN_TOF_PARO && comandoActivo == "FORWARD") {
                        manejador.removeCallbacks(tareaHeartbeat)
                        comandoActivo = null
                    }
                    alTofParo?.invoke(mm)
                    alCambiar()
                }
                texto.startsWith("WD:") -> {
                    val veces = texto.substring(3).toIntOrNull() ?: 0
                    Log.w("SENS_DIAG", "WD: el carro se freno solo (watchdog: 1 s sin comandos); van $veces desde que se encendio")
                    ultimoAvisoSensores = "El carro se frenó solo: no le llegaron comandos en 1 s (WiFi o app ocupada)."
                    alWatchdog?.invoke(veces)
                    alCambiar()
                }
                texto.startsWith("ACK_RUMBO:") -> {
                    Log.i("SENS_DIAG", "firmware: $texto")
                }
                texto.startsWith("ACK_IMU_ESCALA:") || texto.startsWith("IMU_ESCALA:") -> {
                    val ppm = texto.substringAfter(':').toInt()
                    escalaImuPpm = ppm
                    Log.i("SENS_DIAG", "firmware: $texto (escala del giroscopio en uso: $ppm ppm)")
                    if (texto.startsWith("ACK_") && escalaEsperada == ppm) {
                        terminarEscala(true)
                    }
                    alCambiar()
                }
                texto == "NAK_IMU_ESCALA" -> {
                    Log.w("SENS_DIAG", "el carro rechazó la escala del giroscopio (NAK_IMU_ESCALA: ¿en marcha o fuera de rango?)")
                    terminarEscala(false)
                }
                texto.startsWith("ACK_TOPE_AUTO:") || texto.startsWith("TOPE_AUTO:") -> {
                    val pwm = texto.substringAfter(':').toIntOrNull()
                    if (pwm != null) {
                        topeAutoConfirmado = pwm
                        Log.i("SENS_DIAG", "firmware: $texto (tope avance AUTO=$pwm)")
                        if (texto.startsWith("ACK_") && topeAutoEsperado == pwm) {
                            terminarTopeAuto(true)
                        }
                        alCambiar()
                    }
                }
                texto == "NAK_TOPE_AUTO" -> {
                    Log.w("SENS_DIAG", "el carro rechazó el tope de avance AUTO (NAK_TOPE_AUTO)")
                    terminarTopeAuto(false)
                }
                texto.startsWith("RUMBO:") -> {
                    val p = texto.substring(6).split(",")
                    if (p.size >= 5) {
                        ultimoRumbo = "encendido ${p[0]}, en marcha ${p[1]}, objetivo ${p[2].toInt() / 10.0}°, corrección ${p[3]}‰, aprendida ${p[4]}‰"
                        Log.i("SENS_DIAG", "firmware: $texto (encendido,en_marcha,objetivo_x10,corr_mil,aprendido_mil)")
                        alCambiar()
                    }
                }
                texto.startsWith("ANT:") || texto.startsWith("ANT_IGNORADO:") -> {
                    Log.i("SENS_DIAG", "firmware: $texto")
                }
                texto.startsWith("ARR:") -> {
                    val p = texto.substring(4).split(",")
                    if (p.size >= 3) {
                        arranquesAnotados = p[0].toIntOrNull() ?: 0
                        arranquesConReintentos = p[1].toIntOrNull() ?: 0
                        arranquesDetalle = p[2]
                        imuArranquesAnotados = p.getOrNull(4)?.toIntOrNull() ?: 0
                        imuArranquesConReintentos = p.getOrNull(5)?.toIntOrNull() ?: 0
                        Log.i("SENS_DIAG", "arranques del laser: anotados=$arranquesAnotados con_reintentos=$arranquesConReintentos detalle=${p[2]}")
                        alCambiar()
                    }
                }
                texto.startsWith("IMU_CAL_OK:") -> {
                    sesgoX100 = texto.substring(11).toIntOrNull()
                    ultimoAvisoSensores = "Giroscopio recalibrado: sesgo ${(sesgoX100 ?: 0) / 100.0} °/s"
                    alCambiar()
                }
                texto == "IMU_CAL_FALLO" -> {
                    ultimoAvisoSensores = "No se pudo recalibrar (¿se movió el carro?). Sigue el sesgo anterior."
                    alCambiar()
                }
                texto == "NAK_IMU_CAL" -> {
                    ultimoAvisoSensores = "El carro no está quieto: espera unos segundos sin moverlo y vuelve a probar."
                    alCambiar()
                }
                texto.startsWith("IMU:") -> {
                    val p = texto.substring(4).split(",")
                    if (p.size >= 2) {
                        sesgoX100 = p[1].toIntOrNull()
                        imuMotivo = p.getOrNull(4)?.toIntOrNull() ?: imuMotivo
                        // J16: el tercer campo es el estado del giroscopio (2 = listo). Un ángulo de un giroscopio caído o calibrando no se le pasa al navegador.
                        val estadoImu = p.getOrNull(2)?.toIntOrNull()
                        if (estadoImu == null || estadoImu == 2) {
                            p[0].toIntOrNull()?.let { alImu?.invoke(it) }
                        }
                        alCambiar()
                    }
                }
            }
        } catch (e: NumberFormatException) {
            Log.w("SENS_DIAG", "mensaje de sensores mal formado: $texto")
        }
    }

    // ── Ayudas ────────────────────────────────────────────────────────────

    private fun enviar(texto: String) {
        val enviado = enlace.enviar(texto)
        Log.i(EnlaceOkHttp.ETIQUETA, "enviado=$texto ok=$enviado")
    }

    private fun detenerTemporizadores() {
        manejador.removeCallbacks(tareaHeartbeat)
        manejador.removeCallbacks(tareaPing)
        manejador.removeCallbacks(tareaReintento)
    }

    private fun cambiarEstado(nuevo: Conexion) {
        if (conexion != nuevo) {
            Log.i(EnlaceOkHttp.ETIQUETA, "estado=$nuevo")
            sinConexionDesdeMs = if (nuevo == Conexion.CONECTADO) 0L else if (sinConexionDesdeMs == 0L) android.os.SystemClock.elapsedRealtime() else sinConexionDesdeMs
        }
        conexion = nuevo
        alCambiar()
    }
}
