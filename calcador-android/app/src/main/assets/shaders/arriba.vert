#version 300 es
// Vista desde arriba: un cuadro que llena la pantalla; cada punto sabe qué punto de la hoja es.
uniform mat3 u_NdcAHoja; // (x, y) de la pantalla -> (x, z) de la hoja
layout(location = 0) in vec2 a_Position;
out vec2 v_Hoja;
void main() {
  v_Hoja = (u_NdcAHoja * vec3(a_Position, 1.0)).xy;
  gl_Position = vec4(a_Position, 0.0, 1.0);
}
