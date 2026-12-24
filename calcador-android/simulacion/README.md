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

## v4.4: auditoría y mejoras (mismo simulador; arg 9 = 1 tapa toda la vista 1 s y ARCore brinca 3 cm)

| Cambio | Resultado en simulación | Se queda |
| --- | --- | --- |
| Relocalizador por votos (giro conocido + mapa de marcas) | tapado + brinco de ARCore: v4.3 nunca se recupera (49 mm); v4.4 vuelve a 0.3 mm | sí |
| Afinar la posición de las marcas con cada vista | neutro en estas pruebas, ayuda en sesiones largas | sí |
| Corrección de golpe si ARCore quedó a más de 1 cm | necesario para el relocalizador | sí |
| Exigir paralaje (1.2 cm) antes de confirmar marcas | empeora de cerca: 1.0 a 14.7 mm | no (en 0) |
| Fusión suave ARCore + marcas | más temblor (0.0 a 0.2 mm por cuadro) | no |

## v4.5: grabador de diagnóstico y reproductor

En la app: botón **Grabar diagnóstico** (fila de abajo). Guarda hasta ~24 MB / 45 s en
`Descargas/CalcadorAR/calcador_diag_*.zip`: imagen gris de 640x480 de cada cuadro (JPEG), poses de ARCore,
giroscopio, lo que calculó la app y los eventos (toque, colocación). Al terminar abre "Compartir".

Reproducir una grabación con el mismo código de rastreo:

    javac -d bin ../app/src/main/java/com/guillermo/calcadorar/{RastreoHoja,RastreoCercano,Geo,EscalaHoja,HojaAncla,RastreoMarcas}.java PruebaHoja.java PruebaHoja3D.java Reproducir.java
    java -cp bin Reproducir calcador_diag_XXXX.zip salida/ 15

Saca métricas (de dónde salió la pose, marcas, residuos, tiempo, diferencia con el celular), `serie.csv`
y PNGs con la hoja (azul) y las marcas (verde encontrada, rojo buscada sin encontrar).
`GRABAR=sim.zip java -cp bin PruebaHoja3D ...` genera una grabación simulada con el mismo formato.

## v4.6: primera grabación real (Galaxy Z Fold, 32 s, hoja ya colocada, solo marcas)

`Reproducir` ahora arranca del estado grabado si la hoja ya estaba colocada y salta los cuadros repetidos.

| Hallazgo | Cambio | Resultado en la grabación |
| --- | --- | --- |
| La app rastreaba 2 veces cada cuadro de cámara (pantalla 60 Hz, cámara 30 Hz) | si no hay cuadro nuevo se repite el dibujo | la mitad de trabajo, mismo resultado |
| Tamaño de hoja 27% grande (30.3 x 41.8 cm) porque nunca se vieron las orillas | tamaño real con las marcas contra los metros de ARCore | 24.2 x 33.4 cm; escala marcas/ARCore de 1.28 a 0.98–1.00 |
| Marcas buscadas en orden del mapa (amontonadas) | se reparten por una rejilla 4x3 de la imagen | neutro aquí y en el simulador |
| Temblor del punto que se mira (lejos, 12–28 cm) | (por lo anterior) | p90 1.85 a 1.44 mm; de cerca 0.04 mm |

## v4.7: segunda grabación real (60 s, con colocación)

ARCore dejó de rastrear 10 s (poca textura: papel blanco de cerca) y las marcas sostuvieron el dibujo
todo ese tiempo. Al volver, ARCore decía "rastreando" pero se fue 24 cm con el celular quieto.
Prueba nueva: `-Dtapar=true` tapa las marcas 15 cuadros de cada 100 (`-Dsinduda=true` = lógica anterior).

| Hallazgo | Cambio | Resultado |
| --- | --- | --- |
| Tamaño de hoja inestable (24 → 16 cm): la mediana solo recordaba 3–4 muestras y mezclaba antes/después de perder ARCore | 3000 razones, se corta al perder ARCore, 1 s de espera al volver, cambios suaves tras las primeras | estable: 24.6–24.9 cm en las dos grabaciones |
| Al taparse las marcas se seguía a ARCore aunque estuviera desviado | se mide cuánto se separa ARCore de las marcas; si no es confiable se sostiene con el giroscopio (hasta 2 s) y se predice desde ahí | tapando 15 de cada 100 cuadros: antes se perdía para siempre (120 mm), ahora 0.4 mm mediana y siempre vuelve |
| El giro para predecir era solo el del último cuadro | giro acumulado desde la última pose por marcas | |
| Relocalizador solo probaba alturas ±15% (se bajó 4 cm de 12 tapado) | alturas de 0.6x a 1.6x | |
| Perdido un rato, las marcas buenas se borraban por "fallar" (mapa quedó en 5) | sin pose comprobada no se castiga a las marcas | mapa intacto |
| Simulador | — | sin cambios en inclinación y en tapado + brinco de ARCore |

## v4.8: tres grabaciones de la 4.7 ("funcionó raro")

`-Ddetectar=true` reproduce también la detección de la hoja al tocar (con ancla propia).

| Hallazgo | Cambio | Resultado |
| --- | --- | --- |
| La hoja no se detectaba 3 veces seguidas (caía a "superficie" a 2 m): la calibración de orilla de la hoja anterior seguía puesta | `detectar()` busca sin calibración vieja; `reiniciar()` la borra | se detecta en todos los cuadros; hoja de 25 cm en vez de plano a 2 m |
| ARCore "pegaba" en el piso (hoja de 1.5 m) | distancia de ARCore solo si da una hoja de 8 a 60 cm; si no, 25 cm y luego se mide | |
| Acercándose desde lejos no se creaban marcas (de lejos las cruces eran muy chicas y de cerca no había pose comprobada) | se crean marcas con ARCore si es confiable y hubo pose comprobada hace ≤3 s | grabación 014141: cuadros con marcas 153 → 336 |
| Al no creerle a ARCore el dibujo se congelaba 2 s | 1 s | |

## v4.9: modos nuevos (en la fila "Vista arriba · No tapar mano · Revisar", solo en AR)

- **Vista arriba**: cámara virtual justo encima del punto que mira el celular (mismo giro y tamaño
  aparente, sin inclinación, suavizada). Cada punto de la hoja se busca en la textura de la cámara con
  `afín(NDC→textura) · proyección · vista · ancla`. Verificado numéricamente (`/tmp/verif.py`): sin
  inclinación la vista de arriba es idéntica a la de AR; con inclinación no se espeja y el toque cae
  en el mismo punto de la hoja.
- **No tapar mano**: el shader del dibujo mira la cámara en 5 puntos de la hoja separados 2.5 mm;
  piel, colores fuertes (lápiz) o muy oscuro en 4 o 5 → no se pinta ahí. Los trazos finos no cuentan.
  Probado en las fotos a color (lápiz amarillo, mano, pantalón oscuro): el papel queda libre.
- **Revisar**: líneas del dibujo (celdas de hasta 256 de lado, lo más oscuro de cada celda) en rojo;
  pasan a verde cuando en la imagen hay un trazo más oscuro que el papel de alrededor (anillo de 3 mm,
  tolerancia 1.2 mm). Se acumula y se muestra el % trazado.
