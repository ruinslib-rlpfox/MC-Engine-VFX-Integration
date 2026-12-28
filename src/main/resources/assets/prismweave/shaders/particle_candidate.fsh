#version 330
#extension GL_ARB_separate_shader_objects : require
layout(location=0) flat in vec4 sphere;
layout(location=1) flat in vec4 energy;
layout(location=0) out vec4 position;
layout(location=1) out vec4 power;
void main() { position=sphere; power=energy; }
