# Banco de pruebas del modo cerca

Video sintético de una hoja (fibras tenues + trazos) vista desde 40 cm hasta ~6 cm, con verdad
conocida, ARCore simulado (bueno lejos, se desvía y se pierde de cerca) y giroscopio con deriva.

```
python3 sim.py SEMILLA FIBRA RUIDO NOMBRE DERIVA_RUMBO [mano|mentiroso] [VELOCIDAD]
javac -d bin ../app/src/main/java/com/guillermo/calcadorar/RastreoCercano.java Prueba.java
java -cp bin Prueba NOMBRE solo-arcore   # línea base
java -cp bin Prueba NOMBRE               # método nuevo
python3 evalua.py NOMBRE                 # error del dibujo sobre el papel (mm)
```

Resultados v4.1 (cerca, < 13 cm; mediana / peor 5 %):

| Escenario | ARCore solo | Modo cerca |
| --- | --- | --- |
| base | 37.5 / 74.1 mm | 1.1 / 1.3 mm |
| fibra muy tenue | 35.7 / 70.5 mm | 1.2 / 1.4 mm |
| mano y lápiz tapando | 37.5 / 74.1 mm | 0.9 / 1.1 mm |
| mano + 2x rápido | 34.3 / 71.7 mm | 0.5 / 0.7 mm |
| mano + 3x rápido | 39.7 / 72.8 mm | se oculta 25 de 140 cuadros y se re-engancha |

## v4.3: marcas en la hoja (`PruebaHoja3D`, args `semilla textura trazos sombra png altura marcas trayectoria`)

Hoja sobre la tapa de una laptop (1.8 cm sobre la mesa, 2° de inclinación), papel casi sin textura,
28 marcas (cruces y puntos de lápiz) y 2 pedazos de tape. Error del dibujo sobre el papel (mm, mediana/p95):

| Caso | v4.2 (orillas) | v4.3 (orillas + marcas) |
| --- | --- | --- |
| Inclinando hasta 40°, de cerca y girando (trayectoria 1) | 0.2–9.1 / hasta 11.5 | 0.0–0.3 / 0.4 |
| Muy de cerca (9 cm) | se oculta | 0.9 / 2.5 de cerca |
| Sin marcas | igual que v4.2 | igual que v4.2 |
