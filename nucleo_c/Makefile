# Módulos en C estándar del núcleo (calibración, trayectoria, obstáculos, fusión, movimiento visual y navegador): sin librerías externas ni -lm.
#   make test   compila y ejecuta las pruebas de los módulos
#   make clean  borra los ejecutables
CC     = gcc
CFLAGS = -std=c99 -Wall -Wextra -Wpedantic -Werror

all: pruebas_esquive_confirmado

pruebas_esquive_confirmado: pruebas_esquive_confirmado.c fusion.c simulador_navegador.c simulador_navegador.h navegador.c navegador.h trayectoria.c obstaculos.c mascara_vision.c calibracion.c
	$(CC) $(CFLAGS) -O2 -o $@ pruebas_esquive_confirmado.c fusion.c simulador_navegador.c navegador.c trayectoria.c obstaculos.c mascara_vision.c calibracion.c -lm

all: pruebas_calgiro pruebas_calibracion pruebas_trayectoria pruebas_obstaculos pruebas_piso pruebas_fusion pruebas_movimiento pruebas_navegador pruebas_video_stats pruebas_prueba_obstaculo pruebas_corredor pruebas_pisos_dificiles pruebas_cualquiera pruebas_movimiento_piso pruebas_celdas pruebas_sesion_compartida pruebas_latencia_video pruebas_ruta_editor pruebas_sim_ruta pruebas_mascara pruebas_reincorporacion_j15 pruebas_precision_j16 pruebas_vision_tele pruebas_diagnostico_30nov

pruebas_reincorporacion_j15: pruebas_reincorporacion_j15.c sim_ruta.c ruta_editor.c simulador_navegador.c navegador.c trayectoria.c obstaculos.c mascara_vision.c calibracion.c
	$(CC) $(CFLAGS) -O2 -o $@ pruebas_reincorporacion_j15.c sim_ruta.c ruta_editor.c simulador_navegador.c navegador.c trayectoria.c obstaculos.c mascara_vision.c calibracion.c

# J16: precisión en simulación. Compila también firmware_carro/rumbo.c para comprobar que la réplica de RUMBO del simulador da lo mismo.
pruebas_precision_j16: pruebas_precision_j16.c sim_ruta.c sim_ruta.h ruta_editor.c simulador_navegador.c simulador_navegador.h navegador.c navegador.h trayectoria.c obstaculos.c mascara_vision.c calibracion.c calibracion.h ../firmware_carro/rumbo.c ../firmware_carro/rumbo.h ../firmware_carro/config.h
	$(CC) $(CFLAGS) -O2 -I../firmware_carro -o $@ pruebas_precision_j16.c sim_ruta.c ruta_editor.c simulador_navegador.c navegador.c trayectoria.c obstaculos.c mascara_vision.c calibracion.c ../firmware_carro/rumbo.c

# AUTÓNOMO V2: banco realista (mundo sintético con cámara de celdas, láser de cono, detector estadístico y fotometría). El informe de 1000 corridas y la
# comparación contra v1.1 y la rama de partida los hace scripts/compuertas_autonomo.py.
pruebas_autonomo_v2: pruebas_autonomo_v2.c mundo_v2.c mundo_v2.h simulador_navegador.c simulador_navegador.h navegador.c navegador.h trayectoria.c obstaculos.c obstaculos.h mascara_vision.c calibracion.c fusion.c fusion.h corredor.c
	$(CC) $(CFLAGS) -O2 -o $@ pruebas_autonomo_v2.c mundo_v2.c simulador_navegador.c navegador.c trayectoria.c obstaculos.c mascara_vision.c calibracion.c fusion.c corredor.c -lm

autonomo: pruebas_autonomo_v2
	./pruebas_autonomo_v2 1000

# J16: el informe completo (1000 corridas por escenario y configuración); no lo corre make test porque tarda.
precision: pruebas_precision_j16
	./pruebas_precision_j16 1000

pruebas_calibracion: pruebas_calibracion.c calibracion.c calibracion.h
	$(CC) $(CFLAGS) -o $@ pruebas_calibracion.c calibracion.c

pruebas_trayectoria: pruebas_trayectoria.c trayectoria.c trayectoria.h calibracion.c calibracion.h
	$(CC) $(CFLAGS) -o $@ pruebas_trayectoria.c trayectoria.c calibracion.c

pruebas_obstaculos: pruebas_obstaculos.c obstaculos.c obstaculos.h
	$(CC) $(CFLAGS) -o $@ pruebas_obstaculos.c obstaculos.c

pruebas_piso: pruebas_piso.c obstaculos.c obstaculos.h
	$(CC) $(CFLAGS) -o $@ pruebas_piso.c obstaculos.c

pruebas_fusion: pruebas_fusion.c fusion.c fusion.h obstaculos.c obstaculos.h
	$(CC) $(CFLAGS) -o $@ pruebas_fusion.c fusion.c obstaculos.c

pruebas_vision_tele: pruebas_vision_tele.c vision_tele.c vision_tele.h obstaculos.c obstaculos.h
	$(CC) $(CFLAGS) -o $@ pruebas_vision_tele.c vision_tele.c obstaculos.c

pruebas_movimiento: pruebas_movimiento.c movimiento_visual.c movimiento_visual.h
	$(CC) $(CFLAGS) -o $@ pruebas_movimiento.c movimiento_visual.c

pruebas_navegador: pruebas_navegador.c simulador_navegador.c simulador_navegador.h navegador.c navegador.h trayectoria.c trayectoria.h obstaculos.c obstaculos.h mascara_vision.c mascara_vision.h calibracion.c calibracion.h
	$(CC) $(CFLAGS) -o $@ pruebas_navegador.c simulador_navegador.c navegador.c trayectoria.c obstaculos.c mascara_vision.c calibracion.c

pruebas_video_stats: pruebas_video_stats.c video_stats.c video_stats.h
	$(CC) $(CFLAGS) -o $@ pruebas_video_stats.c video_stats.c

pruebas_prueba_obstaculo: pruebas_prueba_obstaculo.c prueba_obstaculo.c prueba_obstaculo.h
	$(CC) $(CFLAGS) -o $@ pruebas_prueba_obstaculo.c prueba_obstaculo.c

pruebas_corredor: pruebas_corredor.c corredor.c corredor.h obstaculos.c obstaculos.h
	$(CC) $(CFLAGS) -o $@ pruebas_corredor.c corredor.c obstaculos.c

pruebas_pisos_dificiles: pruebas_pisos_dificiles.c pisos_sinteticos.c pisos_sinteticos.h obstaculos.c obstaculos.h
	$(CC) $(CFLAGS) -o $@ pruebas_pisos_dificiles.c pisos_sinteticos.c obstaculos.c

pruebas_cualquiera: pruebas_cualquiera.c cualquiera.c cualquiera.h fusion.c fusion.h corredor.c corredor.h obstaculos.c obstaculos.h
	$(CC) $(CFLAGS) -o $@ pruebas_cualquiera.c cualquiera.c fusion.c corredor.c obstaculos.c

pruebas_movimiento_piso: pruebas_movimiento_piso.c movimiento_piso.c movimiento_piso.h fusion.c fusion.h corredor.c corredor.h obstaculos.c obstaculos.h
	$(CC) $(CFLAGS) -o $@ pruebas_movimiento_piso.c movimiento_piso.c fusion.c corredor.c obstaculos.c -lm

pruebas_celdas: pruebas_celdas.c paquete_celdas.c paquete_celdas.h pisos_sinteticos.c pisos_sinteticos.h obstaculos.c obstaculos.h
	$(CC) $(CFLAGS) -o $@ pruebas_celdas.c paquete_celdas.c pisos_sinteticos.c obstaculos.c

pruebas_sesion_compartida: pruebas_sesion_compartida.c sesion_compartida.c sesion_compartida.h
	$(CC) $(CFLAGS) -o $@ pruebas_sesion_compartida.c sesion_compartida.c

pruebas_latencia_video: pruebas_latencia_video.c latencia_video.c latencia_video.h
	$(CC) $(CFLAGS) -o $@ pruebas_latencia_video.c latencia_video.c

pruebas_ruta_editor: pruebas_ruta_editor.c ruta_editor.c ruta_editor.h trayectoria.c trayectoria.h calibracion.c calibracion.h
	$(CC) $(CFLAGS) -o $@ pruebas_ruta_editor.c ruta_editor.c trayectoria.c calibracion.c

pruebas_sim_ruta: pruebas_sim_ruta.c sim_ruta.c sim_ruta.h ruta_editor.c ruta_editor.h simulador_navegador.c simulador_navegador.h navegador.c navegador.h trayectoria.c obstaculos.c mascara_vision.c mascara_vision.h calibracion.c
	$(CC) $(CFLAGS) -o $@ pruebas_sim_ruta.c sim_ruta.c ruta_editor.c simulador_navegador.c navegador.c trayectoria.c obstaculos.c mascara_vision.c calibracion.c

pruebas_diagnostico_30nov: pruebas_diagnostico_30nov.c navegador.c navegador.h trayectoria.c obstaculos.c mascara_vision.c calibracion.c
	$(CC) $(CFLAGS) -o $@ pruebas_diagnostico_30nov.c navegador.c trayectoria.c obstaculos.c mascara_vision.c calibracion.c

pruebas_calgiro: pruebas_calgiro.c calgiro.c calgiro.h calibracion.c calibracion.h
	$(CC) $(CFLAGS) -o $@ pruebas_calgiro.c calgiro.c calibracion.c

pruebas_mascara: pruebas_mascara.c mascara_vision.c mascara_vision.h obstaculos.c obstaculos.h
	$(CC) $(CFLAGS) -o $@ pruebas_mascara.c mascara_vision.c obstaculos.c

test: all
	./pruebas_esquive_confirmado
	./pruebas_calibracion
	./pruebas_calgiro
	./pruebas_trayectoria
	./pruebas_obstaculos
	./pruebas_piso
	./pruebas_fusion
	./pruebas_vision_tele
	./pruebas_movimiento
	./pruebas_navegador
	./pruebas_video_stats
	./pruebas_prueba_obstaculo
	./pruebas_corredor
	./pruebas_pisos_dificiles
	./pruebas_cualquiera
	./pruebas_movimiento_piso
	./pruebas_celdas
	./pruebas_sesion_compartida
	./pruebas_latencia_video
	./pruebas_ruta_editor
	./pruebas_mascara
	./pruebas_sim_ruta
	./pruebas_reincorporacion_j15
	./pruebas_precision_j16
	./pruebas_diagnostico_30nov

clean:
	rm -f pruebas_esquive_confirmado pruebas_esquive_confirmado.exe pruebas_autonomo_v2 pruebas_autonomo_v2.exe
	rm -f pruebas_reincorporacion_j15 pruebas_reincorporacion_j15.exe pruebas_precision_j16 pruebas_precision_j16.exe pruebas_diagnostico_30nov pruebas_diagnostico_30nov.exe
	rm -f pruebas_calgiro pruebas_calgiro.exe pruebas_calibracion pruebas_calibracion.exe pruebas_trayectoria pruebas_trayectoria.exe pruebas_obstaculos pruebas_obstaculos.exe pruebas_piso pruebas_piso.exe pruebas_fusion pruebas_fusion.exe pruebas_vision_tele pruebas_vision_tele.exe pruebas_movimiento pruebas_movimiento.exe pruebas_navegador pruebas_navegador.exe pruebas_video_stats pruebas_video_stats.exe pruebas_prueba_obstaculo pruebas_prueba_obstaculo.exe pruebas_corredor pruebas_corredor.exe pruebas_pisos_dificiles pruebas_pisos_dificiles.exe pruebas_cualquiera pruebas_cualquiera.exe pruebas_movimiento_piso pruebas_movimiento_piso.exe pruebas_celdas pruebas_celdas.exe pruebas_sesion_compartida pruebas_sesion_compartida.exe pruebas_latencia_video pruebas_latencia_video.exe pruebas_ruta_editor pruebas_ruta_editor.exe pruebas_sim_ruta pruebas_sim_ruta.exe

.PHONY: all test clean precision autonomo
