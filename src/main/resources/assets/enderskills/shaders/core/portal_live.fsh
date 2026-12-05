#version 330

#moj_import <minecraft:dynamictransforms.glsl>
#moj_import <minecraft:globals.glsl>

uniform sampler2D Sampler0;

in vec4 vertexColor;
in vec2 texCoord0;

out vec4 fragColor;

void main() {
    // the picture of the other side was drawn for the whole screen: read it at this very pixel
    vec3 seen = texture(Sampler0, gl_FragCoord.xy / ScreenSize).rgb;
    // the vertex alpha says how much of it shows (1 in the middle, less near the rim, where the portal's color comes in)
    fragColor = vec4(mix(vertexColor.rgb, seen, vertexColor.a), 1.0) * vec4(ColorModulator.rgb, 1.0);
}
