#version 300 es
precision mediump float;
// Textura con alfa premultiplicado (asi la sube Android).
uniform sampler2D u_Texture;
uniform float u_Opacity;
uniform int u_Mode;      // 0 original, 1 blanco y negro con contraste
uniform int u_Grid;      // 1 = cuadricula de 4x4
in vec2 v_TexCoord;
layout(location = 0) out vec4 o_FragColor;
void main() {
  vec4 c = texture(u_Texture, v_TexCoord);
  if (u_Mode == 1 && c.a > 0.0) {
    float l = dot(c.rgb / c.a, vec3(0.299, 0.587, 0.114));
    l = clamp((l - 0.5) * 1.7 + 0.5, 0.0, 1.0);
    c.rgb = vec3(l) * c.a;
  }
  c *= u_Opacity;
  if (u_Grid == 1) {
    vec2 g = abs(fract(v_TexCoord * 4.0 + 0.5) - 0.5) / fwidth(v_TexCoord * 4.0);
    float line = 1.0 - clamp(min(g.x, g.y), 0.0, 1.0);
    vec2 e = min(v_TexCoord, 1.0 - v_TexCoord) / fwidth(v_TexCoord);
    line = max(line, 1.0 - clamp(min(e.x, e.y), 0.0, 1.0));
    vec4 gc = vec4(1.0, 0.36, 0.54, 1.0) * 0.85;
    c = gc * line + c * (1.0 - gc.a * line);
  }
  o_FragColor = c;
}
