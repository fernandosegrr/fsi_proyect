/*
 * SensoresActivity.kt — Pantalla SENSORES: el giroscopio (MPU6050) y el sensor láser (VL53L0X) del carro. Se abre desde la lista de Calibración.
 *
 * GUÍA DE LECTURA
 *  1. INTERRUPTORES: «Usar giroscopio» (los giros de las rutas se piden al carro por ángulo medido) y «Usar sensor de distancia» (el freno de emergencia del láser y la confirmación de la
 *     cámara). Se guardan en Ajustes y se copian a ControlLogica (usarGiroscopio / usarSensorDistancia). Apagados, el sistema se comporta como antes: sirve para comparar. Solo valen si el
 *     carro avisó (CAPS) que el sensor funciona.
 *  2. ESTADO en vivo (cada 250 ms y cuando llega un SENS): giroscopio ok/mal, ángulo y sesgo; láser ok/mal y distancia en mm. «Recalibrar giroscopio» manda IMU_CAL (el carro debe estar
 *     quieto) y «Ángulo en cero» manda IMU_CERO.
 *  3. PRUEBA DE GIRO de 90° a la izquierda o a la derecha con dos métodos: «por ángulo» (GIRAR:±90, el carro frena cuando el giroscopio mide 90°) o «por tiempo» (LEFT o RIGHT durante los ms
 *     de la calibración). Se compara lo que midió el giroscopio y cuánto tardó: queda en pantalla y en el log (SENS_DIAG prueba_giro ...). Si el giroscopio no está disponible el método por
 *     tiempo solo informa los ms.
 *  4. La conexión es la compartida de toda la app (SesionCarro); esta pantalla entra con el número de usuario de Calibración. Al salir se manda STOP. El botón PARO está siempre abajo.
 *  5. J16, ESCALA DEL GIROSCOPIO: con el carro alineado con una línea del piso se guarda el ángulo (quieto: dos SENS a 400 ms que casi no cambian); el usuario lo gira vueltas
 *     completas (a mano o con los botones de 90°) y lo vuelve a alinear; con lo que midió el giroscopio, CalGiroNativa.escala (nucleo_c/calgiro.c) da la corrección nueva y
 *     «Guardar en el carro» la manda (IMU_ESCALA:<ppm>, el firmware la guarda en su memoria). Solo con un firmware que anuncia IMUS en CAPS.
 */
package com.fsi.carro

import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.View
import android.widget.RadioGroup
import android.widget.TextView
import com.google.android.material.button.MaterialButton
import com.google.android.material.materialswitch.MaterialSwitch

class SensoresActivity : androidx.appcompat.app.AppCompatActivity() {

    companion object {
        const val ETIQUETA = "SENS_DIAG"
        private const val ESPERA_ASENTAR_MS = 900L   // después de un giro por tiempo, lo que se espera a que el carro termine de moverse antes de leer el ángulo
        private const val ESPERA_GIRO_MS = 6000L     // si el firmware no contesta a un giro por ángulo en este tiempo, se avisa
        private const val ESCALA_QUIETO_MS = 400L    // J16: dos lecturas del ángulo separadas este tiempo...
        private const val ESCALA_QUIETO_X10 = 3      // ...que no difieren más de 0.3° = el carro está quieto
        private const val ESCALA_MAX_MS = 120_000L   // J16: una medición más larga deja pesar la deriva del giroscopio: se repite
    }

    private lateinit var logica: ControlLogica
    private lateinit var ajustes: Ajustes
    private lateinit var guardada: CalibracionGuardada
    private val reloj = Handler(Looper.getMainLooper())

    private lateinit var interruptorGiro: MaterialSwitch
    private lateinit var interruptorLaser: MaterialSwitch
    private lateinit var interruptorAutoridad: MaterialSwitch
    private lateinit var interruptorRumbo: MaterialSwitch
    private lateinit var chip: ChipEstado
    private lateinit var textoGiro: TextView
    private lateinit var textoLaser: TextView
    private lateinit var textoAviso: TextView
    private lateinit var textoResultado: TextView
    private lateinit var grupoMetodo: RadioGroup
    private lateinit var botonIzq: MaterialButton
    private lateinit var botonDer: MaterialButton

    private var probando = false          // una prueba de giro en curso
    private var angulo0X10 = 0            // ángulo del giroscopio al empezar una prueba por tiempo
    private var inicioMs = 0L

    // J16: medición de la escala del giroscopio. Paso 0 = sin medir, 1 = ángulo inicial guardado (el usuario gira el carro), 2 = corrección calculada, falta guardarla.
    private lateinit var textoEscala: TextView
    private lateinit var botonEscala: MaterialButton
    private lateinit var botonEscalaCancelar: MaterialButton
    private lateinit var botonEscalaQuitar: MaterialButton
    private lateinit var botonRecalibrar: MaterialButton
    private lateinit var botonCero: MaterialButton
    private var escalaPaso = 0
    private var escalaInicioX10 = 0
    private var escalaInicioMs = 0L
    private var escalaNuevaPpm = 0
    private var escalaEsperando = false   // esperando (ESCALA_QUIETO_MS) la segunda lectura del ángulo
    private var escalaEnviando = false    // esperando que el carro confirme IMU_ESCALA
    private var escalaMensaje = ""

    // Prueba rápida de potencia, avance y frenado en AUTO
    private lateinit var textoAvanceEstado: TextView
    private lateinit var textoAvanceResultado: TextView
    private lateinit var botonAvance: MaterialButton
    private lateinit var botonTof5s: MaterialButton
    private var topePruebaPwm = 170
    private var probandoAvance = false
    private var avanceInicioMs = 0L
    private var avanceAngulo0X10 = 0
    private var avanceMinTofMm = Int.MAX_VALUE
    private var avanceTofParoMm = 0
    private var avanceDuracionMs = 0
    private val tareaFinAvanceTiempo = Runnable { finalizarPruebaAvance("tiempo_${avanceDuracionMs}ms") }
    private var midiendoTof5s = false
    private var tof5sTotal = 0
    private var tof5sValidas = 0
    private val tof5sDists = ArrayList<Int>()
    private val tareaFinTof5s = Runnable { finalizarTof5s() }

    private val refresco = RefrescoAcotado(150L) { mostrar() }
    private val alCambiar: () -> Unit = { refresco.pedir() }

    /** El aviso «el carro no contestó»: se cancela en cuanto llega la respuesta, al empezar otra prueba y al parar (si no, el aviso de una prueba vieja marcaba como fallida la siguiente). */
    private val tareaSinRespuesta = Runnable {
        if (probando) {
            probando = false
            textoResultado.text = "El carro no contestó al giro en ${ESPERA_GIRO_MS / 1000} s (¿sensor caído?)."
            Log.w(ETIQUETA, "prueba_giro sin_respuesta")
            mostrar()
        }
    }

    private val tareaReloj = object : Runnable {
        override fun run() {
            mostrar()
            reloj.postDelayed(this, 250L)
        }
    }

    override fun onCreate(guardado: Bundle?) {
        super.onCreate(guardado)
        setContentView(R.layout.activity_sensores)
        intent.getStringExtra("direccion")?.let { Ajustes(this).direccionCarro = it }   // para pruebas con adb (el servidor falso), igual que en Calibración
        logica = SesionCarro.lograr(this)
        ajustes = Ajustes(this)
        guardada = CalibracionGuardada(this)

        findViewById<TextView>(R.id.barra_titulo).setText(R.string.sens_titulo_corto)
        findViewById<MaterialButton>(R.id.barra_volver).setOnClickListener { finish() }
        interruptorGiro = findViewById(R.id.sens_switch_giro)
        interruptorLaser = findViewById(R.id.sens_switch_laser)
        chip = findViewById(R.id.sens_chip)
        textoGiro = findViewById(R.id.sens_texto_giro)
        textoLaser = findViewById(R.id.sens_texto_laser)
        textoAviso = findViewById(R.id.sens_texto_aviso)
        textoResultado = findViewById(R.id.sens_resultado)
        grupoMetodo = findViewById(R.id.sens_grupo_metodo)
        botonIzq = findViewById(R.id.sens_girar_izq)
        botonDer = findViewById(R.id.sens_girar_der)

        interruptorGiro.isChecked = ajustes.usarGiroscopio
        interruptorLaser.isChecked = ajustes.usarSensorDistancia
        interruptorAutoridad = findViewById(R.id.sens_switch_autoridad)
        interruptorAutoridad.isChecked = ajustes.autoridadLaser
        interruptorAutoridad.setOnCheckedChangeListener { _, encendido ->
            ajustes.autoridadLaser = encendido
            logica.autoridadLaser = encendido
            Log.i(ETIQUETA, "interruptor autoridad_laser=$encendido")
        }
        findViewById<View>(R.id.sens_fila_autoridad).setOnClickListener { interruptorAutoridad.toggle() }
        interruptorRumbo = findViewById(R.id.sens_switch_rumbo)
        interruptorRumbo.isChecked = ajustes.usarRumbo
        interruptorRumbo.setOnCheckedChangeListener { _, encendido ->
            ajustes.usarRumbo = encendido
            logica.usarRumbo = encendido
            Log.i(ETIQUETA, "interruptor usar_rumbo_fw=$encendido")
        }
        findViewById<View>(R.id.sens_fila_rumbo).setOnClickListener { interruptorRumbo.toggle() }
        grupoMetodo.check(R.id.sens_metodo_angulo)
        interruptorGiro.setOnCheckedChangeListener { _, encendido ->
            ajustes.usarGiroscopio = encendido
            logica.usarGiroscopio = encendido
            Log.i(ETIQUETA, "interruptor usar_giroscopio=$encendido")
            mostrar()
        }
        interruptorLaser.setOnCheckedChangeListener { _, encendido ->
            ajustes.usarSensorDistancia = encendido
            logica.usarSensorDistancia = encendido
            Log.i(ETIQUETA, "interruptor usar_sensor_distancia=$encendido")
            logica.pedirCapacidades()   // le avisa al carro (TOF_USO) para que su freno de emergencia se apague o se encienda
            mostrar()
        }
        findViewById<View>(R.id.sens_fila_giro).setOnClickListener { interruptorGiro.toggle() }
        findViewById<View>(R.id.sens_fila_laser).setOnClickListener { interruptorLaser.toggle() }
        botonRecalibrar = findViewById(R.id.sens_recalibrar)
        botonCero = findViewById(R.id.sens_cero)
        botonRecalibrar.setOnClickListener { logica.recalibrarGiroscopio() }
        botonCero.setOnClickListener { logica.ponerAnguloCero() }
        textoEscala = findViewById(R.id.sens_escala_texto)
        botonEscala = findViewById(R.id.sens_escala_paso)
        botonEscalaCancelar = findViewById(R.id.sens_escala_cancelar)
        botonEscalaQuitar = findViewById(R.id.sens_escala_quitar)
        botonEscala.setOnClickListener { pasoEscala() }
        botonEscalaCancelar.setOnClickListener {
            escalaPaso = 0
            escalaMensaje = "Medición cancelada."
            Log.i(ETIQUETA, "escala_giroscopio cancelada")
            mostrar()
        }
        botonEscalaQuitar.setOnClickListener { guardarEscala(0) }
        botonIzq.setOnClickListener { probarGiro(90) }
        botonDer.setOnClickListener { probarGiro(-90) }
        textoAvanceEstado = findViewById(R.id.sens_avance_estado)
        textoAvanceResultado = findViewById(R.id.sens_avance_resultado)
        botonAvance = findViewById(R.id.sens_avance_empezar)
        botonTof5s = findViewById(R.id.sens_tof_5s)
        findViewById<MaterialButton>(R.id.sens_tope_170).setOnClickListener { fijarTopePrueba(170) }
        findViewById<MaterialButton>(R.id.sens_tope_160).setOnClickListener { fijarTopePrueba(160) }
        findViewById<MaterialButton>(R.id.sens_tope_140).setOnClickListener { fijarTopePrueba(140) }
        findViewById<MaterialButton>(R.id.sens_tope_120).setOnClickListener { fijarTopePrueba(120) }
        findViewById<MaterialButton>(R.id.sens_tope_menos).setOnClickListener { fijarTopePrueba((topePruebaPwm - 5).coerceIn(80, 170)) }
        findViewById<MaterialButton>(R.id.sens_tope_mas).setOnClickListener { fijarTopePrueba((topePruebaPwm + 5).coerceIn(80, 170)) }
        botonAvance.setOnClickListener { iniciarPruebaAvance() }
        botonTof5s.setOnClickListener { iniciarTof5s() }
        findViewById<MaterialButton>(R.id.sens_paro).setOnClickListener {
            Haptica.corta(this)
            parar("PARO")
        }
        PantallasLog.abierta("SENSORES")
    }

    override fun onResume() {
        super.onResume()
        logica.usarGiroscopio = ajustes.usarGiroscopio
        logica.usarSensorDistancia = ajustes.usarSensorDistancia
        logica.autoridadLaser = ajustes.autoridadLaser
        logica.usarRumbo = ajustes.usarRumbo
        SesionCarro.escuchar(alCambiar)
        SesionCarro.entrar(this, SesionNativa.USUARIO_CALIBRACION)
        logica.pedirPerfil(ControlLogica.Perfil.AUTO)   // SENS solo llega con el perfil AUTO
        logica.alGiro = { codigo, objetivo, real, ms, ant -> alRespuestaGiro(codigo, objetivo, real, ms, ant) }
        logica.alSens = { _, mm, banderas -> registrarSensPrueba(mm, banderas) }
        logica.alTofParo = { mm ->
            if (probandoAvance) {
                avanceTofParoMm = mm
                finalizarPruebaAvance("TOF_PARO:${mm} mm")
            }
        }
        reloj.removeCallbacks(tareaReloj)
        reloj.post(tareaReloj)
        mostrar()
    }

    override fun onPause() {
        escalaPaso = 0           // J16: al volver no se sabe qué pasó con el carro: la medición de la escala empieza de nuevo
        escalaEsperando = false
        refresco.cancelar()
        parar("pantalla en segundo plano")
        logica.alGiro = null
        logica.alSens = null
        logica.alTofParo = null
        logica.quitarTopeAuto()
        reloj.removeCallbacks(tareaReloj)
        SesionCarro.dejarDeEscuchar(alCambiar)
        SesionCarro.salir(SesionNativa.USUARIO_CALIBRACION)
        super.onPause()
    }

    override fun onNewIntent(intento: Intent) {
        super.onNewIntent(intento)
        setIntent(intento)
        procesarAccionIntent(intento)
    }

    private fun procesarAccionIntent(intento: Intent?) {
        val accion = intento?.getStringExtra("accion") ?: return
        intento.removeExtra("accion")
        when (accion) {
            "avance" -> {
                val tope = intento.getIntExtra("tope", topePruebaPwm).coerceIn(80, 170)
                val duracionMs = intento.getIntExtra("duracion_ms", 0)
                val esperarLaser = intento.getBooleanExtra("esperar_laser", false)
                val rumboForzado = when (intento.getStringExtra("rumbo")?.lowercase()) {
                    "on", "true", "1" -> true
                    "off", "false", "0" -> false
                    else -> null
                }
                val durEfectiva = when {
                    duracionMs > 0 -> duracionMs.coerceIn(300, 10000)
                    esperarLaser -> 6000
                    else -> 0
                }
                topePruebaPwm = tope
                iniciarPruebaAvance(durEfectiva, rumboForzado)
            }
            "tof_5s" -> iniciarTof5s()
            "giro" -> probarGiro(intento.getIntExtra("grados", 90))
            "balance" -> {
                val valor = intento.getIntExtra("valor", 0)
                if (valor in 800..1000) {
                    logica.enviarBalance(ControlLogica.Perfil.AUTO, valor, 1000L) { ok ->
                        Log.i(ETIQUETA, "balance_adb valor=$valor ok=$ok")
                    }
                }
            }
            "paro" -> parar("PARO adb")
        }
    }

    private fun parar(motivo: String) {
        if (probandoAvance) {
            finalizarPruebaAvance(motivo)
            return
        }
        reloj.removeCallbacksAndMessages(null)
        reloj.removeCallbacks(tareaSinRespuesta)
        reloj.post(tareaReloj)
        if (probando) {
            Log.i(ETIQUETA, "prueba_giro cancelada: $motivo")
        }
        probando = false
        midiendoTof5s = false
        escalaEsperando = false   // J16: la segunda lectura del ángulo que estuviera pendiente se canceló arriba (hay que volver a tocar el botón)
        logica.rumbo(false)
        logica.parar()
        mostrar()
    }

    // ── J16: escala del giroscopio ────────────────────────────────────────

    /** El último SENS es reciente (menos de 500 ms), con el giroscopio listo y sin calibrar. */
    private fun anguloFresco(): Boolean {
        val b = logica.banderasSens
        return logica.ultimoSensMs != 0L && android.os.SystemClock.elapsedRealtime() - logica.ultimoSensMs < 500L && b and 1 != 0 && b and 8 == 0
    }

    /** Lee el ángulo con el carro QUIETO: dos lecturas separadas ESCALA_QUIETO_MS que no difieren más de ESCALA_QUIETO_X10. Llama a `listo` con el ángulo (décimas) o con null. */
    private fun anguloQuieto(listo: (Int?) -> Unit) {
        if (!anguloFresco()) {
            listo(null)
            return
        }
        val primero = logica.anguloX10
        escalaEsperando = true
        reloj.postDelayed({
            escalaEsperando = false
            val segundo = logica.anguloX10
            listo(if (anguloFresco() && kotlin.math.abs(segundo - primero) <= ESCALA_QUIETO_X10) segundo else null)
        }, ESCALA_QUIETO_MS)
        mostrar()
    }

    /** El botón principal de la tarjeta: Empezar (guarda el ángulo inicial), Terminé (calcula la corrección) o Guardar en el carro. */
    private fun pasoEscala() {
        when (escalaPaso) {
            0 -> anguloQuieto { angulo ->
                if (angulo == null) {
                    escalaMensaje = "No hay un ángulo estable del giroscopio: deja el carro quieto (y el giroscopio listo) y vuelve a tocar Empezar."
                } else {
                    escalaInicioX10 = angulo
                    escalaInicioMs = android.os.SystemClock.elapsedRealtime()
                    escalaPaso = 1
                    escalaMensaje = "Ángulo inicial guardado (${"%.1f".format(angulo / 10.0)}°). Gira el carro dos vueltas completas hacia el mismo lado, vuelve a alinearlo con la línea y toca Terminé."
                    Log.i(ETIQUETA, "escala_giroscopio inicio_x10=$angulo escala_actual_ppm=${logica.escalaImuPpm}")
                }
                mostrar()
            }
            1 -> anguloQuieto { angulo ->
                val duracion = android.os.SystemClock.elapsedRealtime() - escalaInicioMs
                val actual = logica.escalaImuPpm
                if (angulo == null) {
                    escalaMensaje = "El carro todavía se mueve (o se perdió el giroscopio): déjalo quieto, alineado, y vuelve a tocar Terminé."
                } else if (actual == null) {
                    escalaPaso = 0
                    escalaMensaje = "El carro ya no anuncia la escala (¿se reconectó con otro firmware?). Empieza de nuevo."
                } else if (duracion > ESCALA_MAX_MS) {
                    escalaPaso = 0
                    escalaMensaje = "Tardaste más de ${ESCALA_MAX_MS / 60_000} minutos: la deriva del giroscopio pesaría en la medida. Empieza de nuevo."
                } else {
                    val medido = angulo - escalaInicioX10
                    val r = CalGiroNativa.escala(medido, actual)
                    Log.i(ETIQUETA, "escala_giroscopio medido_x10=$medido ms=$duracion codigo=${r[CalGiroNativa.ESC_CODIGO]} vueltas=${r[CalGiroNativa.ESC_VUELTAS]} " +
                        "error_ppm=${r[CalGiroNativa.ESC_ERROR_PPM]} nueva_ppm=${r[CalGiroNativa.ESC_NUEVA_PPM]} anterior_ppm=$actual")
                    val grados = "%.1f".format(medido / 10.0)
                    when (r[CalGiroNativa.ESC_CODIGO]) {
                        CalGiroNativa.ESC_OK -> {
                            escalaNuevaPpm = r[CalGiroNativa.ESC_NUEVA_PPM]
                            escalaPaso = 2
                            escalaMensaje = "Midió $grados° en ${r[CalGiroNativa.ESC_VUELTAS]} vuelta(s): con la escala de ahora el giroscopio lee " +
                                "${"%+.2f".format(r[CalGiroNativa.ESC_ERROR_PPM] / 10000.0)} %. Corrección nueva: ${"%+d".format(escalaNuevaPpm)} ppm. Toca Guardar en el carro."
                        }
                        CalGiroNativa.ESC_POCO -> {
                            escalaPaso = 0
                            escalaMensaje = "Midió $grados°: menos de una vuelta completa. Empieza de nuevo."
                        }
                        CalGiroNativa.ESC_NO_CUADRA -> {
                            escalaPaso = 0
                            escalaMensaje = "Midió $grados°: no cuadra con vueltas completas (¿quedó bien alineado? ¿contaste bien las vueltas?). Empieza de nuevo."
                        }
                        else -> {
                            escalaPaso = 0
                            escalaMensaje = "La corrección saldría de ${"%+d".format(r[CalGiroNativa.ESC_NUEVA_PPM])} ppm (más de ±5 %): revisa la alineación y empieza de nuevo."
                        }
                    }
                }
                mostrar()
            }
            else -> guardarEscala(escalaNuevaPpm)
        }
    }

    /** Manda la corrección al carro y espera su confirmación (el firmware la guarda en su memoria y la usa en los giros, en SENS y en RUMBO). */
    private fun guardarEscala(ppm: Int) {
        escalaEnviando = true
        mostrar()
        logica.enviarEscalaImu(ppm, 1500L) { ok ->
            escalaEnviando = false
            escalaPaso = 0
            escalaMensaje = if (ok) "Guardada en el carro: ${"%+d".format(ppm)} ppm. Ya la usan los giros, SENS y el rumbo."
                            else "El carro no la confirmó (¿se estaba moviendo? ¿firmware anterior?): no se guardó."
            Log.i(ETIQUETA, "escala_giroscopio guardar ppm=$ppm confirmado=$ok")
            mostrar()
        }
    }

    // ── Estado en pantalla ────────────────────────────────────────────────

    private fun ponerSiCambia(vista: TextView, texto: String) {
        if (vista.text.toString() != texto) {
            vista.text = texto
        }
    }

    private fun mostrar() {
        val conectado = logica.conexion == ControlLogica.Conexion.CONECTADO
        val giroOk = logica.capsGiroscopio == true
        val laserOk = logica.capsLaser == true
        val contesto = logica.capsGiroscopio != null
        ponerSiCambia(findViewById(R.id.sens_versiones), "${logica.versionFirmware}\nApp ${BuildConfig.VERSION_NAME} (${BuildConfig.GIT_HASH})")
        when {
            !conectado -> chip.poner(Nivel.AVISO, getString(R.string.sens_chip_sin_conexion))
            !contesto -> chip.poner(Nivel.AVISO, getString(R.string.sens_chip_ninguno))
            giroOk && laserOk -> chip.poner(Nivel.OK, getString(R.string.sens_chip_ok))
            giroOk || laserOk -> chip.poner(Nivel.AVISO, getString(R.string.sens_chip_parcial))
            else -> chip.poner(Nivel.ERROR, getString(R.string.sens_chip_ninguno))
        }
        val frescoMs = android.os.SystemClock.elapsedRealtime() - logica.ultimoSensMs
        val hayAngulo = giroOk && logica.ultimoSensMs != 0L && frescoMs < 1500L
        val lineaGiro1 = if (!contesto) "Giroscopio: sin respuesta del carro"
            else if (!giroOk) "Giroscopio: ${if (logica.imuEstado == 1) "calibrando sesgo" else "MAL (motivo ${logica.imuMotivo})"}; las rutas usan giros por tiempo"
            else "Giroscopio: ok · " + (if (hayAngulo) "ángulo ${"%.1f".format(logica.anguloX10 / 10.0)}°" else "ángulo —") +
                (logica.sesgoX100?.let { " · sesgo ${"%.2f".format(it / 100.0)} °/s" } ?: "") + (if (logica.usarGiroscopio) " · en uso" else " · apagado")
        val lineaGiro2 = "Reintentos del sesgo: ${logica.imuReintentos}. Últimos arranques con reintentos del giroscopio: ${logica.imuArranquesConReintentos} de ${logica.imuArranquesAnotados}."
        // J16: si este firmware sabe sostener el rumbo al avanzar y si las rutas lo van a usar (lo decide ControlLogica.rumboActivo).
        val lineaGiro3 = "Rumbo al avanzar: " + when (logica.capsRumbo) {
            null -> "sin respuesta del carro"
            false -> "este firmware no lo tiene (anterior a J16)"
            true -> if (logica.rumboActivo) "disponible · en uso en las rutas" else if (!logica.usarRumbo) "disponible · apagado" else "disponible · no actúa sin el giroscopio"
        } + (if (logica.ultimoRumbo.isNotEmpty()) "\nÚltimo estado del rumbo: ${logica.ultimoRumbo}" else "")
        ponerSiCambia(textoGiro, "$lineaGiro1\n$lineaGiro2\n$lineaGiro3")

        val hayDistancia = laserOk && logica.ultimoSensMs != 0L && frescoMs < 1500L
        val textoLaserNuevo = buildString {
            append(
                if (!contesto) "Láser: sin respuesta del carro"
                else if (!laserOk) "Láser: MAL (no funciona; sin freno de emergencia)"
                else "Láser: ok · " + (if (!hayDistancia) "distancia —" else if (logica.banderasSens and 4 != 0) "${logica.distanciaMm} mm" else "libre (>1.8 m)") +
                    (if (logica.usarSensorDistancia) " · en uso" else " · apagado")
            )
            if (logica.tofReintentos > 0) append("\n").append(getString(R.string.sens_laser_reintentos, logica.tofReintentos))
            if (logica.arranquesAnotados > 0) append("\n").append(getString(R.string.sens_arranques, logica.arranquesConReintentos, logica.arranquesAnotados))
        }
        ponerSiCambia(textoLaser, textoLaserNuevo)

        val avisoNuevo = if (!conectado) getString(R.string.sens_sin_conexion_prueba) else if (!contesto) getString(R.string.sens_sin_firmware) else
            (if (logica.laserArrancaMal) getString(R.string.sens_aviso_arranques) + "\n" else "") + logica.ultimoAvisoSensores
        ponerSiCambia(textoAviso, avisoNuevo)
        val puedeProbar = conectado && !probando && logica.perfilConfirmado == ControlLogica.Perfil.AUTO
        botonIzq.isEnabled = puedeProbar
        botonDer.isEnabled = puedeProbar

        // J16: escala del giroscopio.
        val escala = logica.escalaImuPpm
        val escalaTextoNuevo = (if (!conectado) "Sin conexión con el carro."
            else if (escala == null) (if (contesto) "Este firmware no la tiene (anterior a J16): no se puede corregir." else "Sin respuesta del carro.")
            else "Corrección en uso: ${"%+d".format(escala)} ppm (${"%+.2f".format(escala / 10000.0)} %)") +
            (if (escalaMensaje.isNotEmpty()) "\n" + escalaMensaje else "")
        ponerSiCambia(textoEscala, escalaTextoNuevo)
        val ocupadoEscala = escalaEsperando || escalaEnviando
        botonEscala.setText(when (escalaPaso) { 1 -> R.string.sens_escala_termine; 2 -> R.string.sens_escala_guardar; else -> R.string.sens_escala_empezar })
        botonEscala.isEnabled = conectado && escala != null && giroOk && !probando && !ocupadoEscala
        botonEscalaCancelar.isEnabled = escalaPaso != 0 && !ocupadoEscala
        botonEscalaQuitar.isEnabled = conectado && escala != null && escala != 0 && escalaPaso == 0 && !probando && !ocupadoEscala
        botonRecalibrar.isEnabled = escalaPaso != 1   // recalibrar o poner el ángulo en cero a mitad de la medición la echaría a perder
        botonCero.isEnabled = escalaPaso != 1
        val conf = logica.topeAutoConfirmado
        val lineaEstado1 = "Tope avance AUTO: $topePruebaPwm PWM · " + when {
            !conectado -> "sin conexión"
            conf == null -> "sin confirmar"
            conf == 0 -> "carro sin tope (210)"
            else -> "carro confirmó $conf PWM"
        }
        val lineaEstado2 = if (probandoAvance) "CORRIENDO (${(android.os.SystemClock.elapsedRealtime() - avanceInicioMs)} ms)..." else "En espera (listo para probar)"
        ponerSiCambia(textoAvanceEstado, "$lineaEstado1\n$lineaEstado2")
        val librePruebas = conectado && !probando && !probandoAvance && !midiendoTof5s && !ocupadoEscala
        botonAvance.isEnabled = librePruebas && logica.perfilConfirmado == ControlLogica.Perfil.AUTO
        botonTof5s.isEnabled = librePruebas
    }

    private fun fijarTopePrueba(pwm: Int) {
        topePruebaPwm = pwm.coerceIn(80, 170)
        if (logica.conexion == ControlLogica.Conexion.CONECTADO) {
            logica.enviarTopeAuto(topePruebaPwm)
        }
        mostrar()
    }

    private fun iniciarPruebaAvance(duracionMs: Int = 0, rumboForzado: Boolean? = null) {
        if (logica.conexion != ControlLogica.Conexion.CONECTADO || probandoAvance || probando || midiendoTof5s) {
            return
        }
        reloj.removeCallbacks(tareaFinAvanceTiempo)
        avanceDuracionMs = duracionMs
        val usarRumboPrueba = when (rumboForzado) {
            null -> logica.rumboActivo
            true -> logica.capsRumbo == true && logica.giroscopioActivo
            false -> false
        }
        logica.pedirPerfil(ControlLogica.Perfil.AUTO)
        textoAvanceResultado.text = "Aplicando tope $topePruebaPwm PWM..."
        logica.enviarTopeAuto(topePruebaPwm, 800L) { ok ->
            if (!ok) {
                textoAvanceResultado.text = "El carro no confirmó TOPE_AUTO:$topePruebaPwm (¿firmware anterior?)."
                mostrar()
                return@enviarTopeAuto
            }
            probandoAvance = true
            avanceInicioMs = android.os.SystemClock.elapsedRealtime()
            avanceAngulo0X10 = logica.anguloX10
            avanceMinTofMm = Int.MAX_VALUE
            avanceTofParoMm = 0
            logica.rumbo(usarRumboPrueba)
            logica.presionar("FORWARD")
            if (duracionMs > 0) {
                reloj.postDelayed(tareaFinAvanceTiempo, duracionMs.toLong())
            }
            Log.i(ETIQUETA, "prueba_avance inicio tope=$topePruebaPwm duracion_ms=$duracionMs rumbo=$usarRumboPrueba")
            mostrar()
        }
    }

    private fun finalizarPruebaAvance(motivo: String) {
        reloj.removeCallbacks(tareaFinAvanceTiempo)
        if (!probandoAvance) {
            return
        }
        val ms = (android.os.SystemClock.elapsedRealtime() - avanceInicioMs).coerceAtLeast(1L)
        probandoAvance = false
        logica.rumbo(false)
        logica.parar()
        val deltaDeg = (logica.anguloX10 - avanceAngulo0X10) / 10.0
        val vel150 = 150000.0 / ms
        val minTxt = if (avanceMinTofMm < Int.MAX_VALUE) "$avanceMinTofMm mm" else "libre"
        val paroTxt = if (avanceTofParoMm > 0) "${avanceTofParoMm} mm" else "ninguno"
        val resumen = String.format(java.util.Locale.US,
            "Fin (%s) · tope=%d PWM\nTiempo=%d ms · vel_si_150cm=%.1f cm/s\nΔIMU=%.1f° · minToF=%s · TOF_PARO=%s",
            motivo, topePruebaPwm, ms, vel150, deltaDeg, minTxt, paroTxt)
        textoAvanceResultado.text = resumen
        Log.i(ETIQUETA, String.format(java.util.Locale.US,
            "prueba_avance fin motivo=%s tope=%d ms=%d vel150=%.2f delta_imu=%.1f min_tof=%s tof_paro=%d",
            motivo, topePruebaPwm, ms, vel150, deltaDeg, minTxt, avanceTofParoMm))
        mostrar()
    }

    private fun registrarSensPrueba(mm: Int, banderas: Int) {
        val valida = (banderas and 4) != 0
        if (probandoAvance && valida && mm in 8..1800 && mm < avanceMinTofMm) {
            avanceMinTofMm = mm
        }
        if (midiendoTof5s) {
            tof5sTotal++
            if (valida && mm in 8..1800) {
                tof5sValidas++
                tof5sDists.add(mm)
            }
        }
    }

    private fun iniciarTof5s() {
        if (logica.conexion != ControlLogica.Conexion.CONECTADO || midiendoTof5s || probando || probandoAvance) {
            return
        }
        midiendoTof5s = true
        tof5sTotal = 0
        tof5sValidas = 0
        tof5sDists.clear()
        textoAvanceResultado.text = "Midiendo ToF quieto durante 5 s..."
        reloj.removeCallbacks(tareaFinTof5s)
        reloj.postDelayed(tareaFinTof5s, 5000L)
        mostrar()
    }

    private fun finalizarTof5s() {
        if (!midiendoTof5s) {
            return
        }
        midiendoTof5s = false
        val pct = if (tof5sTotal > 0) 100.0 * tof5sValidas / tof5sTotal else 0.0
        val ord = tof5sDists.sorted()
        val minTxt = if (ord.isNotEmpty()) "${ord.first()} mm" else "—"
        val medTxt = if (ord.isNotEmpty()) "${ord[ord.size / 2]} mm" else "—"
        val texto = String.format(java.util.Locale.US,
            "ToF 5 s quieto: %d/%d válidas (%.1f%%)\nmín=%s · mediana=%s",
            tof5sValidas, tof5sTotal, pct, minTxt, medTxt)
        textoAvanceResultado.text = texto
        Log.i(ETIQUETA, String.format(java.util.Locale.US,
            "tof_5s validas=%d total=%d pct=%.1f min=%s mediana=%s",
            tof5sValidas, tof5sTotal, pct, minTxt, medTxt))
        mostrar()
    }

    // ── Prueba de giro ────────────────────────────────────────────────────

    /** Gira 90° (positivo = izquierda) con el método elegido. */
    private fun probarGiro(grados: Int) {
        val porAngulo = grupoMetodo.checkedRadioButtonId == R.id.sens_metodo_angulo
        if (logica.conexion != ControlLogica.Conexion.CONECTADO) {
            textoResultado.setText(R.string.sens_sin_conexion_prueba)
            return
        }
        if (porAngulo && logica.capsGiroscopio != true) {
            textoResultado.setText(R.string.sens_sin_giroscopio_prueba)
            return
        }
        reloj.removeCallbacks(tareaSinRespuesta)
        probando = true
        inicioMs = android.os.SystemClock.elapsedRealtime()
        angulo0X10 = logica.anguloX10
        val lado = if (grados > 0) "izquierda" else "derecha"
        if (porAngulo) {
            textoResultado.text = "Girando 90° a la $lado por ángulo…"
            Log.i(ETIQUETA, "prueba_giro inicio por=angulo lado=$lado objetivo=$grados")
            logica.girar(grados)
            reloj.postDelayed(tareaSinRespuesta, ESPERA_GIRO_MS)
        } else {
            val lado0 = if (grados > 0) CalibracionNativa.LADO_IZQUIERDA else CalibracionNativa.LADO_DERECHA
            val ms = CalibracionNativa.gradosAMs(guardada.leerAjustada(ControlLogica.Perfil.AUTO), lado0 * 90)
            textoResultado.text = "Girando 90° a la $lado por tiempo ($ms ms)…"
            Log.i(ETIQUETA, "prueba_giro inicio por=tiempo lado=$lado ms_planeados=$ms")
            logica.presionar(if (grados > 0) "LEFT" else "RIGHT")
            reloj.postDelayed({
                logica.parar()
                reloj.postDelayed({ terminarPruebaPorTiempo(grados, ms) }, ESPERA_ASENTAR_MS)
            }, ms.toLong())
        }
        mostrar()
    }

    private fun terminarPruebaPorTiempo(grados: Int, ms: Int) {
        probando = false
        val lado = if (grados > 0) "izquierda" else "derecha"
        val medidoX10 = logica.anguloX10 - angulo0X10
        val hayAngulo = logica.capsGiroscopio == true && android.os.SystemClock.elapsedRealtime() - logica.ultimoSensMs < 1500L
        textoResultado.text = if (hayAngulo) "Por tiempo: $ms ms → el giroscopio midió ${"%.1f".format(Math.abs(medidoX10) / 10.0)}° (pedido 90°)"
            else "Por tiempo: $ms ms (sin giroscopio no se sabe cuánto giró)"
        Log.i(ETIQUETA, "prueba_giro fin por=tiempo lado=$lado objetivo=${Math.abs(grados)} ms=$ms medido_x10=${if (hayAngulo) Math.abs(medidoX10) else -1}")
        mostrar()
    }

    /** Llegó GIRO_OK / GIRO_TIMEOUT / GIRO_ERROR del carro (sirve a la prueba por ángulo; ModoSemiautonomo pone la suya durante una ruta). */
    private fun alRespuestaGiro(codigo: Int, objetivo: Int, realX10: Int, ms: Int, ant: Int) {
        if (!probando) {
            return
        }
        reloj.removeCallbacks(tareaSinRespuesta)
        probando = false
        val estado = when (codigo) {
            NavegadorNativa.GIRO_OK -> "OK"
            NavegadorNativa.GIRO_TIMEOUT -> "TIMEOUT"
            NavegadorNativa.GIRO_ERROR_CON_DATOS -> "ERROR con ángulo parcial"
            else -> "ERROR (no giró)"
        }
        textoResultado.text = "Por ángulo ($estado): pedido ${Math.abs(objetivo)}°, el giroscopio midió ${"%.1f".format(Math.abs(realX10) / 10.0)}° en $ms ms (ant $ant ms)"
        Log.i(ETIQUETA, "prueba_giro fin por=angulo estado=$estado objetivo=${Math.abs(objetivo)} medido_x10=${Math.abs(realX10)} ms=$ms ant=$ant")
        mostrar()
    }
}
