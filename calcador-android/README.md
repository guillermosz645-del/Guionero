# Calcador AR para Android (ARCore)

Versión nativa del Calcador: la imagen queda anclada a la mesa con ARCore
(cámara + sensores de movimiento), con autoenfoque para acercarte a dar detalles y flash.

- Descarga: Releases → `calcador-android` → `CalcadorAR.apk`
- Requiere "Servicios de Google Play para RA" (el celular lo pide la primera vez).
- Se compila sola con GitHub Actions al cambiar esta carpeta.

## Modo cerca (v4.1)

De cerca ARCore se queda sin puntos. El modo cerca (`RastreoCercano.java`) sigue la hoja como un
ratón óptico: compara cada cuadro con una referencia en 9 parches (correlación de fase) usando la
textura fina del papel y los trazos. El giroscopio da el giro, la imagen da el desplazamiento (con
perspectiva exacta conociendo el plano), ARCore corrige despacio la deriva (filtro complementario:
P según la distancia, I para el rumbo, D = velocidad para predecir). Ignora la mano (manchas grandes
y oscuras) pero usa los trazos delgados. Si se pierde, oculta el dibujo en vez de mostrarlo chueco.
Banco de pruebas en `simulacion/`.

Basada en el ejemplo `hello_ar_kotlin` del ARCore SDK de Google (Apache 2.0);
los archivos en `com/google/ar/core/examples` conservan su licencia original.
