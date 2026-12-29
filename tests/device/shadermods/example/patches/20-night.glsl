// Darker, with a soft edge around the picture
//! stage fragment
//! contains uniform sampler2D diffuse;
//! contains vec4 $colour = texture2D(diffuse, uv);
//! without shadow2D

//! insert before main
#include "lib/edge.glsl"

//! wrap main
#include "lib/edge.glsl"
void main() {
    game_main();
    gl_FragColor.rgb *= edge(uv);
}

//! replace vec4 $colour = texture2D(diffuse, $$where);
vec4 $colour = texture2D(diffuse, $$where, -0.5);
