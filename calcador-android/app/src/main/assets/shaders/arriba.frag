#version 300 es
#extension GL_OES_EGL_image_external_essl3 : require
precision highp float;
// Pinta la hoja "aplanada": cada punto de la hoja se busca en la imagen de la camara.
uniform samplerExternalOES u_Camara;
uniform mat4 u_HojaATex;
in vec2 v_Hoja;
layout(location = 0) out vec4 o_FragColor;
void main() {
  vec4 q = u_HojaATex * vec4(v_Hoja.x, 0.0, v_Hoja.y, 1.0);
  vec2 uv = q.xy / max(q.w, 1e-6);
  if (q.w <= 1e-6 || uv.x < 0.0 || uv.y < 0.0 || uv.x > 1.0 || uv.y > 1.0) {
    o_FragColor = vec4(0.10, 0.10, 0.11, 1.0); // fuera de lo que ve la cámara
    return;
  }
  o_FragColor = vec4(texture(u_Camara, uv).rgb, 1.0);
}
