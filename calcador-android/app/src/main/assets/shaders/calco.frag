#version 300 es
#extension GL_OES_EGL_image_external_essl3 : require
precision highp float;
// La imagen sobre la hoja, con dos extras:
//  u_Mano = 1: no se dibuja encima de la mano, el lapiz o cosas oscuras grandes (se mira la camara
//              en 5 puntos de la hoja separados u_Paso metros; si 4 o 5 no son papel, se oculta).
//  u_Revisar = 1: solo las lineas del dibujo, verde si ya se trazaron (u_Trazado) y rojo si faltan.
uniform sampler2D u_Texture;   // alfa premultiplicado
uniform sampler2D u_Trazado;
uniform samplerExternalOES u_Camara;
uniform mat4 u_HojaATex;       // punto de la hoja -> coordenada de textura de la camara (homogenea)
uniform float u_Opacity;
uniform int u_Mode;
uniform int u_Grid;
uniform int u_Mano;
uniform int u_Revisar;
uniform float u_Blanco;        // brillo del papel (0..1)
uniform float u_Paso;
in vec2 v_TexCoord;
in vec3 v_Hoja;
layout(location = 0) out vec4 o_FragColor;

float luma(vec3 c) { return dot(c, vec3(0.299, 0.587, 0.114)); }

float noPapel(vec3 p) {
  vec4 q = u_HojaATex * vec4(p, 1.0);
  if (q.w <= 1e-6) return 0.0;
  vec2 uv = q.xy / q.w;
  if (uv.x < 0.0 || uv.y < 0.0 || uv.x > 1.0 || uv.y > 1.0) return 0.0;
  vec3 c = texture(u_Camara, uv).rgb;
  float mx = max(c.r, max(c.g, c.b));
  float mn = min(c.r, min(c.g, c.b));
  bool piel = c.r > 0.37 && c.g > 0.16 && c.b > 0.08 && (mx - mn) > 0.06 && (c.r - c.g) > 0.06 && c.r > c.b;
  bool color = (mx - mn) > 0.35 * max(mx, 0.001) && mx > 0.25;
  bool oscuro = luma(c) < 0.35 * u_Blanco;
  return (piel || color || oscuro) ? 1.0 : 0.0;
}

void main() {
  vec4 c = texture(u_Texture, v_TexCoord);
  float l = c.a > 0.0 ? luma(c.rgb / c.a) : 1.0;
  if (u_Revisar == 1) {
    if (c.a < 0.5 || l > 0.5) discard;
    float t = texture(u_Trazado, v_TexCoord).r;
    c = (t > 0.5 ? vec4(0.15, 0.85, 0.30, 1.0) : vec4(1.0, 0.18, 0.22, 1.0)) * 0.9;
  } else {
    if (u_Mode == 1 && c.a > 0.0) c.rgb = vec3(clamp((l - 0.5) * 1.7 + 0.5, 0.0, 1.0)) * c.a;
    c *= u_Opacity;
  }
  if (u_Mano == 1) {
    float n = noPapel(v_Hoja);
    n += noPapel(v_Hoja + vec3(u_Paso, 0.0, 0.0));
    n += noPapel(v_Hoja - vec3(u_Paso, 0.0, 0.0));
    n += noPapel(v_Hoja + vec3(0.0, 0.0, u_Paso));
    n += noPapel(v_Hoja - vec3(0.0, 0.0, u_Paso));
    c *= 1.0 - smoothstep(2.5, 4.5, n);
  }
  if (u_Grid == 1 && u_Revisar == 0) {
    vec2 g = abs(fract(v_TexCoord * 4.0 + 0.5) - 0.5) / fwidth(v_TexCoord * 4.0);
    float line = 1.0 - clamp(min(g.x, g.y), 0.0, 1.0);
    vec2 e = min(v_TexCoord, 1.0 - v_TexCoord) / fwidth(v_TexCoord);
    line = max(line, 1.0 - clamp(min(e.x, e.y), 0.0, 1.0));
    vec4 gc = vec4(1.0, 0.36, 0.54, 1.0) * 0.85;
    c = gc * line + c * (1.0 - gc.a * line);
  }
  o_FragColor = c;
}
