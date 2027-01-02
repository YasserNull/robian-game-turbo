//! at world
//! when shadows
uniform sampler2D robian_Picture, robian_Pass_glow, robian_Texture_grain;
void main() {
    robian_Color = texture(robian_Picture, robian_At) + texture(robian_Pass_glow, robian_At);
    robian_Color.rgb += (texture(robian_Texture_grain, robian_At * 8.0).r - 0.5) * 0.02;
}
