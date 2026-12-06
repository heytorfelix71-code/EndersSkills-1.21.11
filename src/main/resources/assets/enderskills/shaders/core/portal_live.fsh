#version 330

#moj_import <minecraft:dynamictransforms.glsl>
#moj_import <minecraft:globals.glsl>

uniform sampler2D Sampler0;

in vec4 vertexColor;
in vec2 texCoord0;
in vec4 clipPos;

out vec4 fragColor;

void main() {
    // the picture of the other side was drawn for the whole screen: read it at this very spot of the screen (from the position itself, so it
    // is right whatever the size of the picture drawn into, a smaller one for a far portal included)
    vec3 seen = texture(Sampler0, clipPos.xy / clipPos.w * 0.5 + 0.5).rgb;
    // the vertex alpha says how much of it shows (1 in the middle, less near the rim, where the portal's color comes in)
    fragColor = vec4(mix(vertexColor.rgb, seen, vertexColor.a), 1.0) * vec4(ColorModulator.rgb, 1.0);
}
