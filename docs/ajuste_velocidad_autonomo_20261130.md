# Ajuste de velocidad del modo autónomo y frenado compensado (30-nov-2026)

Documento de la versión **v1.2.6**. Resume qué se cambió, qué se midió en el carro y qué **no** se midió. Todas las cifras salen de pruebas físicas del 30-nov-2026 en piso liso de interior con pilas AA nuevas, salvo donde se indica.

## 1. Qué cambió

| Qué | Antes (v1.2.5) | Ahora (v1.2.6) |
|---|---|---|
| Avance recto del modo autónomo (`PERFIL_AUTO`, `FORWARD`) | 210 PWM (~46 cm/s) | tope `TOPE_AUTO` en **170 PWM** (~37 cm/s) |
| Manual rápido (255/255), Manual lento, retroceso (`REVERSE`) y pivotes (255) | sin cambio | **sin cambio** |
| Umbral de paro del láser en autónomo con tope activo | `TOF_PARO_MM = 150` | `TOF_PARO_AUTO_VEL_MM = 240` |
| Umbral de bloqueo de arranque con tope activo | `TOF_BLOQUEO_MM = 180` | `TOF_BLOQUEO_AUTO_VEL_MM = 270` |
| Periodo de medida del láser | `TOF_PERIODO_MS = 45` | `TOF_PERIODO_MS = 33` |
| Configuración del VL53L0X | límite de señal 0.15 MCPS y periodos VCSEL cambiados | valores por defecto de la biblioteca (0.25 MCPS) |

Los límites de seguridad base **no se tocaron**: `TOF_PARO_MM = 150`, `TOF_BLOQUEO_MM = 180`, `TOF_PARO_LECTURAS = 2`, `TOF_PERDIDAS_TOLERADAS = 1` y `TIEMPO_WATCHDOG_MS = 1000`. Los umbrales compensados solo están activos cuando el perfil es AUTO **y** `TOPE_AUTO > 0`; con `TOPE_AUTO:0` o `MODO_MANUAL` el firmware vuelve a `150/180 mm`. Una guarda en `config.h` impide compilar con valores por debajo de `150/180 mm`.

Comando nuevo: `TOPE_AUTO:<80..170|0|OFF>` (responde `ACK_TOPE_AUTO:<n>` o `NAK_TOPE_AUTO`) y `TOPE_AUTO?`. Se borra al pasar a `MODO_MANUAL`, al conectar o desconectar el cliente y cuando actúa el watchdog; se conserva tras un `TOF_PARO`. La app lo pide con valor 170 por defecto (`ModoSemiautonomo.topeAvanceAuto`).

## 2. Por qué se bajó la velocidad

En pisos difíciles el carro a 210 PWM se atascaba. Se midió la curva potencia-velocidad (piso liso, `n=3` por punto) y la prueba de arranque en piso difícil (1500 ms):

| PWM | Piso liso (cm/s) | Piso difícil: distancia en 1500 ms | Arranque en piso difícil |
|---|---|---|---|
| 100 | no medido | 30 cm (20.0 cm/s) | no fiable |
| 120 | no medido | 40 cm (26.7 cm/s) | justo |
| 140 | 31.03 | 45 cm (30.0 cm/s) | sí, mínimo fiable |
| 160 | 34.72 | 50 cm (33.3 cm/s) | sí |
| 190 | 41.25 | 59 cm (39.3 cm/s) | sí |
| 210 | 44.55 | 66 cm (44.0 cm/s) | sí |

Ajuste lineal en piso liso: `v(P) = 0.1970·P + 3.42` cm/s (R² = 0.9852). Se eligió **170 PWM**, que es 140 × 1.214 (más de +20 % de margen sobre el mínimo fiable). Tres corridas de verificación a 170 PWM dieron 35.99, 37.50 y 37.63 cm/s (media **37.04 cm/s**, 27.0 ms/cm).

## 3. Un hallazgo físico: ecos falsos del láser contra el piso

Durante la curva de potencia el láser reportó 162–271 mm con espacio libre delante y disparó `TOF_PARO` falsos (135 mm y 148 mm). La causa fue la configuración del VL53L0X de un cambio anterior (límite de señal 0.15 MCPS y periodos VCSEL modificados) en un sensor montado a ~3.5 cm del piso. Se restauraron los valores por defecto. Después del cambio:

- 5 corridas de frenado sin disparos falsos de piso.
- Medición estática de 5 s con el obstáculo a ~86 cm: **49 de 50 lecturas válidas (98 %)**, mínimo 822 mm, mediana 859 mm.
- Medición estática de 5 s apuntando a espacio abierto: 0 de 50 lecturas válidas (sin ecos falsos de piso).

## 4. Frenado (prueba M5)

Condición: 170 PWM, obstáculo blando, distancia libre medida a mano desde la punta del láser hasta el obstáculo.

| Configuración | Rep | Libre al parar | Contacto |
|---|---|---|---|
| 170 PWM con umbral de 150 mm (antes de compensar) | 1 | ~3 cm | no |
| 170 PWM con umbral de 240 mm | 1 | 10 cm | no |
| | 2 | 11 cm | no |
| | 3 | 12 cm | no |
| | 4 | 12 cm | no |
| | 5 | 12 cm | no |

Con la compensación: mínimo **10 cm**, media **11.4 cm**, **5 de 5** sin contacto (criterio del proyecto `>= 4.5 cm`; objetivo adicional `>= 10 cm`). Las distancias son medidas a mano con regla, sin instrumento adicional.

## 5. Calibración

Se actualizó `ms_por_cm_x10` de 217 a **270** en el celular (copias en local antes y después). Se conservaron `balance_auto = 903`, `giro_factor_auto_izq = 1000` y `giro_factor_auto_der = 1119`. No se repitió la calibración completa de velocidad con el procedimiento de la pantalla de calibración: el valor 270 sale de las mediciones de la sección 2.

## 6. Corridas de `"Recta 200 cm"` con obstáculo blando a ~90 cm

Condición: piso liso de interior, pilas AA nuevas, salida desde la app con "Confirmar y salir". Se hicieron **3 corridas** (no 5), por decisión del equipo tras ver que el comportamiento era repetible.

| Corrida | Duración | Obstáculos esquivados | Giro derecha pedido / hecho | Giro izquierda pedido / hecho | Contacto | Llegó |
|---|---|---|---|---|---|---|
| 1 | 16 s | 1 | 82° / ~92° | 90° / ~93° | no | sí |
| 2 | 14 s | 1 | 81° / ~81° | 90° / ~91° | no | sí (observación: "prácticamente igual" que la 1) |
| 3 | 16 s | 1 | 85° / ~83° | 90° / ~89° | no | sí; sin desviación a la derecha, sobre la misma recta |

Las tres terminaron en `destino_alcanzado`. La **distancia lateral al pasar el obstáculo no se midió** en ninguna corrida.

## 7. Qué NO está medido

- Medición del láser de 5 s con luz solar directa (exterior): **pendiente**.
- Distancia lateral al pasar el obstáculo en las corridas de ruta: **no medida**.
- Solo hay 3 corridas de ruta con esta configuración; no es una muestra estadística.
- El manual en PDF (142 páginas) sigue en la versión v1.2.5 y no se regeneró.
- El frenado aislado se midió a 170 PWM; no se midió a 210 PWM con los umbrales nuevos (ya no se usa ese avance recto en autónomo).
- Sigue el fallo conocido `1/61` en `pruebas_sim_ruta` (`las quince cajas obligan a esquivar`).
- Todas las pruebas físicas siguen siendo una **validación física parcial**.

## 8. Verificación en software (30-nov)

- `make -C pruebas_firmware test`: salida 0 (`pruebas_carro` 180/0, `pruebas_sensores` 315/0, `pruebas_rumbo` 63/0, `pruebas_escalonado` 15/0, `pruebas_camara` 34/0, `verificar_pagina.py` ok).
- `make -C nucleo_c test`: único fallo el conocido `1/61` de `pruebas_sim_ruta`; `pruebas_reincorporacion_j15` 21/0, `pruebas_precision_j16` 46/0, `pruebas_diagnostico_30nov` 19/0; `python scripts/probar_version.py` 21/0.
- Firmware `FW:208aab5-20261130` en el carro y app `APP:0.4-208aab5` en el celular, verificados contra `HEAD` con `scripts/verificar_version.py`.

## 9. Volver atrás

Respaldo local del firmware anterior en `cajas_negras/respaldo_fw_ddbb683/` (con `COMO_REGRESAR.txt`) y de la v1.2.5 en `cajas_negras/respaldo_fw_v1.2.5/`. Estas carpetas son locales y no se publican.
