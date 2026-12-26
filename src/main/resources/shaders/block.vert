#version 330 core
layout (location = 0) in vec3 aPos;
layout (location = 1) in vec2 aTexCoord;
layout (location = 2) in vec3 aNormal;
layout (location = 3) in float aTexIndex; // Индекс текстуры в массиве
layout (location = 4) in float aSkyLight; // Небесный свет 0..1 (мягкий, по вершинам)
layout (location = 5) in float aBlockLight; // Свет от ламп 0..1
layout (location = 6) in float aSun; // Прямое солнце 0..1 (тени)

out vec2 TexCoord;
out vec3 Normal;
out float TexIndex;
out vec2 LightLevels;
out float SunOcclusion;
out vec3 ViewPos;
out vec3 NormalView;
out vec3 LightDirView;
out vec3 WorldPos;

uniform mat4 model;
uniform mat4 view;
uniform mat4 projection;
uniform float uWeird;      // аномалия мира (дрожание блоков)
uniform float uWeirdTime;
uniform vec3 lightDir;

void main() {
    TexCoord = aTexCoord;
    Normal = aNormal;
    TexIndex = aTexIndex;
    LightLevels = vec2(aSkyLight, aBlockLight);
    SunOcclusion = aSun;
    WorldPos = aPos;

    vec3 wp = aPos;
    if (uWeird > 0.0) {
        // Мир «дышит»: мелкая волна по высоте и времени
        float w = sin(wp.y * 1.7 + uWeirdTime * 2.3)
                + sin(wp.x * 0.9 - uWeirdTime * 1.7) * 0.6;
        wp.x += w * uWeird;
        wp.z += w * uWeird * 0.8;
        wp.y += w * uWeird * 0.35;
    }

    vec4 viewPos = view * model * vec4(wp, 1.0);
    ViewPos = viewPos.xyz;
    NormalView = mat3(view) * aNormal;
    LightDirView = mat3(view) * lightDir;

    gl_Position = projection * viewPos;
}