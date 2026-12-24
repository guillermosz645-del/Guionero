#version 300 es
// Imagen acostada en la hoja (modo AR o vista de arriba). Pasa también el punto de la hoja.
uniform mat4 u_ModelViewProjection;
uniform mat4 u_Local; // modelo -> hoja
layout(location = 0) in vec3 a_Position;
layout(location = 1) in vec2 a_TexCoord;
out vec2 v_TexCoord;
out vec3 v_Hoja;
void main() {
  v_TexCoord = a_TexCoord;
  v_Hoja = (u_Local * vec4(a_Position, 1.0)).xyz;
  gl_Position = u_ModelViewProjection * vec4(a_Position, 1.0);
}
