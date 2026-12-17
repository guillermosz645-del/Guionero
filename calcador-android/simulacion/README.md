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
