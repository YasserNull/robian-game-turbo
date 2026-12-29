// What is bright, small and soft
//! at world
//! output glow
//! size 0.25
//! format rgba16f
//! when weather rain snow
#include "lib/edge.glsl"
uniform sampler2D robian_Picture;
void main() {
    robian_Color = max(texture(robian_Picture, robian_At) - 0.8, 0.0) * edge(robian_At);
}
