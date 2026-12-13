#include "TransitionShaderManager.hpp"

#include "BuiltInTransitionsResources.hpp"

#include <iostream>

namespace libprojectM {
namespace Renderer {

TransitionShaderManager::TransitionShaderManager()
    : m_mersenneTwister(m_randomDevice())
{
    const std::array<std::string, 6> builtInTransitions = {
        kTransitionShaderBuiltInCircleGlsl330,
        kTransitionShaderBuiltInPlasmaGlsl330,
        kTransitionShaderBuiltInSimpleBlendGlsl330,
        kTransitionShaderBuiltInSweepGlsl330,
        kTransitionShaderBuiltInWarpGlsl330,
        kTransitionShaderBuiltInZoomBlurGlsl330
    };

    for (const auto& shaderCode : builtInTransitions)
    {
        auto compiled = CompileTransitionShader(shaderCode);
        if (compiled != nullptr)
        {
            m_transitionShaders.push_back(std::move(compiled));
        }
    }

    if (m_transitionShaders.empty())
    {
        // Fallback 2D-only crossfade shader for older GPUs that reject sampler3D uniforms or complex transition shaders
#ifdef USE_GLES
        constexpr char fallbackHeader[] = "#version 300 es\nprecision mediump float;\n";
#else
        constexpr char fallbackHeader[] = "#version 330\n";
#endif
        static const char* kFallback2DTransitionFrag =
            "uniform sampler2D iChannel0;\n"
            "uniform sampler2D iChannel1;\n"
            "uniform vec3 iResolution;\n"
            "uniform vec4 durationParams;\n"
            "out vec4 fragColor;\n"
            "void main() {\n"
            "    vec2 uv = gl_FragCoord.xy / max(iResolution.xy, vec2(1.0));\n"
            "    vec4 col0 = texture(iChannel0, uv);\n"
            "    vec4 col1 = texture(iChannel1, uv);\n"
            "    fragColor = mix(col0, col1, clamp(durationParams.y, 0.0, 1.0));\n"
            "}\n";
        try
        {
            auto fallbackShader = std::make_shared<Shader>();
            fallbackShader->CompileProgram(
                std::string(fallbackHeader) + kTransitionVertexShaderGlsl330,
                std::string(fallbackHeader) + kFallback2DTransitionFrag
            );
            m_transitionShaders.push_back(std::move(fallbackShader));
        }
        catch (...)
        {
            // Leave m_transitionShaders empty; ProjectM will fall back to hard cuts.
        }
    }
}

auto TransitionShaderManager::RandomTransition() -> std::shared_ptr<Shader>
{
    if (m_transitionShaders.empty())
    {
        return {};
    }

    return m_transitionShaders.at(m_mersenneTwister() % m_transitionShaders.size());
}

auto TransitionShaderManager::CompileTransitionShader(const std::string& shaderBodyCode) -> std::shared_ptr<Shader>
{
#ifdef USE_GLES
    // GLES also requires a precision specifier for variables and 3D samplers
    constexpr char versionHeader[] = "#version 300 es\n\nprecision mediump float;\nprecision mediump sampler3D;\n";
#else
    constexpr char versionHeader[] = "#version 330\n\n";
#endif

    std::string fragmentShaderSource(static_cast<const char*>(versionHeader));
    fragmentShaderSource.append(kTransitionShaderHeaderGlsl330);
    fragmentShaderSource.append("\n");
    fragmentShaderSource.append(shaderBodyCode);
    fragmentShaderSource.append("\n");
    fragmentShaderSource.append(kTransitionShaderMainGlsl330);

    try
    {
        auto transitionShader = std::make_shared<Shader>();
        transitionShader->CompileProgram(static_cast<const char*>(versionHeader) + kTransitionVertexShaderGlsl330, fragmentShaderSource);
        return transitionShader;
    }
    catch (const ShaderException&)
    {
        return {};
    }
    catch (...)
    {
        return {};
    }
}

} // namespace Renderer
} // namespace libprojectM
