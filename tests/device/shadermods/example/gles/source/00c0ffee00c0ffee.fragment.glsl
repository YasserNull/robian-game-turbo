#version 300 es
precision mediump float;
uniform vec3 u_fog;
out vec4 color;
void main() { color = vec4(u_fog, 1.0); }
