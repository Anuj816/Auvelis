#include "MotionVectors.hpp"

#include "MilkdropStaticShaders.hpp"

#include <Renderer/TextureManager.hpp>

namespace libprojectM {
namespace MilkdropPreset {

MotionVectors::MotionVectors(PresetState& presetState)
    : RenderItem()
    , m_presetState(presetState)
{
    auto staticShaders = libprojectM::MilkdropPreset::MilkdropStaticShaders::Get();
    GLint maxVertexTextureUnits = 0;
    glGetIntegerv(GL_MAX_VERTEX_TEXTURE_IMAGE_UNITS, &maxVertexTextureUnits);

    if (maxVertexTextureUnits > 0)
    {
        try
        {
            m_motionVectorShader.CompileProgram(staticShaders->GetPresetMotionVectorsVertexShader(),
                                                staticShaders->GetUntexturedDrawFragmentShader());
            m_shaderCompiled = true;
        }
        catch (...)
        {
            m_shaderCompiled = false;
        }
    }

    if (!m_shaderCompiled)
    {
        // Older mobile GPUs with GL_MAX_VERTEX_TEXTURE_IMAGE_UNITS == 0 fail when compiling a vertex shader
        // that samples a sampler2D (warp_coordinates). Fall back to a lightweight vertex shader without vertex texture fetch.
        static const char* kFallbackMotionVectorsVert =
            "#version 300 es\n"
            "precision mediump float;\n"
            "layout(location = 0) in vec2 vertex_position;\n"
            "layout(location = 1) in vec4 vertex_color;\n"
            "layout(location = 2) in int vertex_index;\n"
            "uniform mat4 vertex_transformation;\n"
            "uniform float length_multiplier;\n"
            "uniform float minimum_length;\n"
            "out vec4 fragment_color;\n"
            "void main() {\n"
            "    vec2 pos = vertex_position * 2.0 - 1.0;\n"
            "    if (vertex_index % 2 == 1) {\n"
            "        pos += vec2(minimum_length * max(length_multiplier, 1.0));\n"
            "    }\n"
            "    gl_Position = vertex_transformation * vec4(pos.x, -pos.y, 0.0, 1.0);\n"
            "    fragment_color = vertex_color;\n"
            "}\n";
        try
        {
            m_motionVectorShader.CompileProgram(kFallbackMotionVectorsVert,
                                                staticShaders->GetUntexturedDrawFragmentShader());
            m_shaderCompiled = true;
        }
        catch (...)
        {
            m_shaderCompiled = false;
        }
    }

    RenderItem::Init();
}

void MotionVectors::InitVertexAttrib()
{
    glEnableVertexAttribArray(0);
    glDisableVertexAttribArray(1);
    glEnableVertexAttribArray(2);

    glVertexAttribPointer(0, 2, GL_FLOAT, GL_FALSE, sizeof(MotionVectorVertex), reinterpret_cast<void*>(offsetof(MotionVectorVertex, x)));
    glVertexAttribIPointer(2, 1, GL_INT, sizeof(MotionVectorVertex), reinterpret_cast<void*>(offsetof(MotionVectorVertex, index)));
}

void MotionVectors::Draw(const PerFrameContext& presetPerFrameContext, std::shared_ptr<Renderer::Texture> motionTexture)
{
    // Don't draw if shader unavailable on this hardware or invisible.
    if (!m_shaderCompiled || !motionTexture || *presetPerFrameContext.mv_a < 0.0001f)
    {
        return;
    }

    int countX = static_cast<int>(*presetPerFrameContext.mv_x);
    int countY = static_cast<int>(*presetPerFrameContext.mv_y);

    if (countX <= 0 || countY <= 0)
    {
        return;
    }

    float divertX = static_cast<float>(*presetPerFrameContext.mv_x) - static_cast<float>(countX);
    float divertY = static_cast<float>(*presetPerFrameContext.mv_y) - static_cast<float>(countY);

    if (countX > 64)
    {
        countX = 64;
        divertX = 0.0f;
    }
    if (countY > 48)
    {
        countY = 48;
        divertY = 0.0f;
    }

    auto const divertX2 = static_cast<float>(*presetPerFrameContext.mv_dx);
    auto const divertY2 = static_cast<float>(*presetPerFrameContext.mv_dy);

    // Clamp X/Y diversions to 0..1
    if (divertX < 0.0f)
    {
        divertX = 0.0f;
    }
    if (divertX > 1.0f)
    {
        divertX = 1.0f;
    }
    if (divertY < 0.0f)
    {
        divertY = 0.0f;
    }
    if (divertY > 1.0f)
    {
        divertY = 1.0f;
    }

    // Tweaked this a bit to ensure lines are always at least a bit more than 1px long.
    // Line smoothing makes some of them disappear otherwise.
    float const inverseWidth = 1.25f / static_cast<float>(m_presetState.renderContext.viewportSizeX);
    float const inverseHeight = 1.25f / static_cast<float>(m_presetState.renderContext.viewportSizeY);
    float const minimumLength = sqrtf(inverseWidth * inverseWidth + inverseHeight * inverseHeight);

    std::vector<MotionVectorVertex> lineVertices(static_cast<std::size_t>(countX + 1) * 2); // countX + 1 lines for each grid row, 2 vertices each.

    glEnable(GL_BLEND);
    glBlendFunc(GL_SRC_ALPHA, GL_ONE_MINUS_SRC_ALPHA);

    m_motionVectorShader.Bind();
    m_motionVectorShader.SetUniformMat4x4("vertex_transformation", PresetState::orthogonalProjection);
    m_motionVectorShader.SetUniformFloat("length_multiplier", static_cast<float>(*presetPerFrameContext.mv_l));
    m_motionVectorShader.SetUniformFloat("minimum_length", minimumLength);

    m_motionVectorShader.SetUniformInt("warp_coordinates", 0);

    motionTexture->Bind(0, m_sampler);

    glVertexAttrib4f(1,
                     static_cast<float>(*presetPerFrameContext.mv_r),
                     static_cast<float>(*presetPerFrameContext.mv_g),
                     static_cast<float>(*presetPerFrameContext.mv_b),
                     static_cast<float>(*presetPerFrameContext.mv_a));

    glBindVertexArray(m_vaoID);
    glBindBuffer(GL_ARRAY_BUFFER, m_vboID);

    glLineWidth(1);
#ifndef USE_GLES
    glEnable(GL_LINE_SMOOTH);
#endif

    for (int y = 0; y < countY; y++)
    {
        float const posY = (static_cast<float>(y) + 0.25f) / (static_cast<float>(countY) + divertY + 0.25f - 1.0f) - divertY2;

        if (posY > 0.0001f && posY < 0.9999f)
        {
            int vertex = 0;
            for (int x = 0; x < countX; x++)
            {
                float const posX = (static_cast<float>(x) + 0.25f) / (static_cast<float>(countX) + divertX + 0.25f - 1.0f) + divertX2;

                if (posX > 0.0001f && posX < 0.9999f)
                {
                    lineVertices[vertex].x = posX;
                    lineVertices[vertex].y = posY;
                    lineVertices[vertex].index = vertex;

                    lineVertices[vertex + 1] = lineVertices[vertex];
                    lineVertices[vertex + 1].index++;

                    vertex += 2;
                }
            }

            // Draw a row of lines.
            if (m_lastVertexCount >= vertex)
            {
                glBufferSubData(GL_ARRAY_BUFFER, 0, sizeof(MotionVectorVertex) * vertex, lineVertices.data());
            }
            else
            {
                glBufferData(GL_ARRAY_BUFFER, sizeof(MotionVectorVertex) * vertex, lineVertices.data(), GL_STREAM_DRAW);
                m_lastVertexCount = vertex;
            }
            glDrawArrays(GL_LINES, 0, static_cast<GLsizei>(vertex));
        }
    }

    glBindBuffer(GL_ARRAY_BUFFER, 0);
    glBindVertexArray(0);

#ifndef USE_GLES
    glDisable(GL_LINE_SMOOTH);
#endif

    Renderer::Shader::Unbind();

    glDisable(GL_BLEND);
}

} // namespace MilkdropPreset
} // namespace libprojectM
