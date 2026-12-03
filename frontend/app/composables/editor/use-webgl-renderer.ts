import { acquireDisplayContext, DisplayLimitError, releaseDisplayContext, reserveRasterMemory, releaseRasterMemory } from '@/services/editor/raster-memory'
import { loadEditorImage, type EditorImageOptions } from '@/services/editor/editor-image'
import { ThickLineRenderer, type LineData } from '@/webgl/editor/thick-line-renderer'
import { DashedLineRenderer } from '@/webgl/editor/dashed-line-renderer'
import { SelectionOverlayRenderer } from '@/webgl/editor/selection-overlay'
import { ResourcePool } from '@/webgl/editor/resource-pool'
import { PolygonRenderer } from '@/webgl/editor/polygon-renderer'
import { FillRenderer } from '@/webgl/editor/fill-renderer'
import { TextureManager } from '@/webgl/editor/texture-manager'
import { ShaderProgramManager } from '@/webgl/editor/shader-program-manager'
import { GeometryCache } from '@/webgl/editor/geometry-cache'
import { ReadingOrderRenderer } from '@/webgl/editor/reading-order-renderer'
import { UniformStateCache } from '@/webgl/editor/uniform-state-cache'
import { drawPolygonOutlineWithStyle } from '@/webgl/editor/polygon-outline-dispatch'
import { resolvePolygonRenderStyle, withAlpha, type PolygonRenderPhase, type ResolvedPolygonRenderStyle } from '@/webgl/editor/polygon-style-resolver'
import { PolygonType } from '@/models/editor'
import { getViewModePolygonType, indexPolygonsById, normalizeLayoutViewMode, visibilityService } from '@/services/editor/visibility-service'
import type { VisibilityContext } from '@/services/editor/visibility-service'
import { computeElementConfidence, confidenceToHeatRgba, scaleConfidenceForHeatmap } from '@/utils/editor/confidence-heatmap'
import { useEditorStore } from '@/stores/editor/editor.store'
import { useEditorUiStore } from '@/stores/editor/editor.ui.store'
import { getEditorSession } from '@/session/editor/editor-session'
import type { View, ImageSize, AspectRatioScale, Point, PcGts as DocumentModel } from '@/models/editor'
import { BASELINE_STYLE, RASTER_IMAGE_SHADOW, RENDER_SIZES, CANVAS_BACKGROUND, RENDER_THICKNESS, RENDER_COLORS, AUTO_PARENT_INDICATOR, RENDER_ALPHA, LINE_WIDTH_PRESETS, VERTEX_SIZE_PRESETS, TABLE_OVERLAY, type RGBA } from '@/utils/editor/editor-constants'
import { WEBGL_CORE, WEBGL_GEOMETRY } from '@/webgl/editor/webgl-constants'
import type { RenderablePolygon, WebGLRenderState } from '@/types/editor/rendering'
import type { LabelSet } from '@/models/editor/labels'
import { createScopedLogger } from '@/services/editor/logger-service'
import { isPageFrameType } from '@/utils/editor/page-frame'
import { sharesRowOrColumn } from '@/utils/editor/table/table-geometry'

const log = createScopedLogger('WebGLRenderer')

type RenderState = WebGLRenderState

const normalizeViewMode = normalizeLayoutViewMode

interface RenderFrameContext {
  renderState: RenderState
  visibility: VisibilityContext
  hiddenPolygonIds: Set<string>
  hiddenPolylineIds: Set<string>
  selectedPolygonIds: Set<string>
  selectedPolylineIds: Set<string>
  labelConflictIds: Set<string>
  regionColors: { document: DocumentModel | undefined, labelSet: LabelSet | null, cache: Map<string, RGBA> }
}

interface GeometryCacheStats {
  size: number
  version: number
}

export interface UseWebGLRendererReturn {
  gl: () => WebGL2RenderingContext | null
  imageSize: Ref<ImageSize>

  initGL: (triangulatePolygon?: (points: Point[]) => number[]) => void

  renderFrame: (
    renderState: WebGLRenderState,
    aspectRatioScale: Ref<AspectRatioScale> | AspectRatioScale,
    view: View,
    triangulatePolygon: (points: Point[]) => number[]
  ) => void
  stopRenderLoop: () => void

  loadAndRender: (src: string, options?: EditorImageOptions) => Promise<void>

  invalidateGeometry: (polygonId: string) => void
  invalidateMultipleGeometry: (polygonIds: string[]) => void
  clearGeometryCache: () => void
  pruneGeometryCache: (activePolygonIds: Set<string>) => void
  getGeometryCacheStats: () => GeometryCacheStats | null
  startReadingOrderAnimation: () => void
  stopReadingOrderAnimation: () => void

  cleanup: () => void
}

/**
 * Main WebGL renderer composable - orchestrates all rendering components
 */
export function useWebglRenderer(canvasRef: Ref<HTMLCanvasElement | null>): UseWebGLRendererReturn {
  const editorUiStore = useEditorUiStore()

  let gl: WebGL2RenderingContext | null = null
  let resourcePool: ResourcePool | null = null
  let shaderManager: ShaderProgramManager | null = null
  let textureManager: TextureManager | null = null
  let geometryCache: GeometryCache | null = null
  let uniformState: UniformStateCache | null = null

  let polygonRenderer: PolygonRenderer | null = null
  let fillRenderer: FillRenderer | null = null
  let thickLineRenderer: ThickLineRenderer | null = null
  let dashedLineRenderer: DashedLineRenderer | null = null
  let selectionOverlayRenderer: SelectionOverlayRenderer | null = null
  let readingOrderRenderer: ReadingOrderRenderer | null = null
  let framesUntilLineCachePrune = 120
  let renderFrameContext: RenderFrameContext | null = null

  let animationFrameId: number | null = null

  let imageProgram: WebGLProgram | null = null
  let imageTexture: WebGLTexture | null = null
  let imageVao: WebGLVertexArrayObject | null = null
  let imageLoadSequence = 0
  let imageLoadController: AbortController | null = null
  const imageSize = ref<ImageSize>({ width: 1, height: 1 })
  const displayContextOwner = {}

  function getActiveDocument(): DocumentModel | undefined {
    const editorStore = useEditorStore()
    const canvasId = editorStore.activeCanvasId
    if (!canvasId) return undefined
    const session = getEditorSession(canvasId)
    return session?.document.value ?? undefined
  }

  function getActiveLabelSet(): LabelSet | null {
    const editorStore = useEditorStore()
    return editorStore.labelSet ?? null
  }

  function getLineWidth(): number {
    const editorUiStore = useEditorUiStore()
    const preset = editorUiStore.globalSettings.defaultLineWidth
    return LINE_WIDTH_PRESETS[preset] ?? LINE_WIDTH_PRESETS.normal
  }

  function getVertexSizeMultiplier(): number {
    const preset = useEditorUiStore().globalSettings.defaultVertexSize
    return VERTEX_SIZE_PRESETS[preset] ?? VERTEX_SIZE_PRESETS.normal
  }

  function createRenderFrameContext(renderState: RenderState): RenderFrameContext {
    const hiddenPolygonIds = new Set(renderState.hiddenPolygonIds.value)
    const hiddenPolylineIds = new Set(renderState.hiddenPolylineIds.value)

    return {
      renderState,
      hiddenPolygonIds,
      hiddenPolylineIds,
      selectedPolygonIds: new Set(renderState.selectedPolygonIds.value),
      selectedPolylineIds: new Set(renderState.selectedPolylineIds.value),
      labelConflictIds: new Set(renderState.labelConflictIds ?? []),
      regionColors: { document: getActiveDocument(), labelSet: getActiveLabelSet(), cache: new Map() },
      visibility: {
        selectedPolygonIndex: renderState.selectedPolygonIndex.value,
        selectedPolylineIndex: renderState.selectedPolylineIndex.value,
        allPolygons: renderState.polygons,
        allPolylines: renderState.polylines,
        viewMode: normalizeViewMode(renderState.viewMode),
        hiddenPolygonIds,
        hiddenPolylineIds,
        temporaryHoverPolygonId: editorUiStore.temporaryHoverPolygonId,
        temporaryHoverPolylineId: editorUiStore.temporaryHoverPolylineId,
        polygonsById: indexPolygonsById(renderState.polygons)
      }
    }
  }

  function getRenderFrameContext(renderState: RenderState): RenderFrameContext {
    if (renderFrameContext?.renderState === renderState) return renderFrameContext
    renderFrameContext = createRenderFrameContext(renderState)
    return renderFrameContext
  }

  function getRotationForScale(scale: AspectRatioScale): { rotationCos: number, rotationSin: number } {
    const rotationCos = (typeof scale.rotationCos === 'number' && isFinite(scale.rotationCos)) ? scale.rotationCos : 1
    const rotationSin = (typeof scale.rotationSin === 'number' && isFinite(scale.rotationSin)) ? scale.rotationSin : 0
    return { rotationCos, rotationSin }
  }

  function setUniform1f(program: WebGLProgram, name: string, value: number): void {
    if (!uniformState) return
    uniformState.uniform1f(uniformState.getLocation(program, name), value)
  }

  function setUniform2f(program: WebGLProgram, name: string, x: number, y: number): void {
    if (!uniformState) return
    uniformState.uniform2f(uniformState.getLocation(program, name), x, y)
  }

  function setUniform4f(program: WebGLProgram, name: string, x: number, y: number, z: number, w: number): void {
    if (!uniformState) return
    uniformState.uniform4f(uniformState.getLocation(program, name), x, y, z, w)
  }

  function setProgramRotation(program: WebGLProgram, scale: AspectRatioScale): void {
    if (!gl) return
    const { rotationCos, rotationSin } = getRotationForScale(scale)
    setUniform2f(program, 'u_rotation', rotationCos, rotationSin)

    const fallbackAspect = (gl.canvas.width > 0 && gl.canvas.height > 0) ? (gl.canvas.width / gl.canvas.height) : 1
    const rotationAspect = (typeof scale.rotationAspect === 'number' && isFinite(scale.rotationAspect) && scale.rotationAspect > 0)
      ? scale.rotationAspect
      : fallbackAspect
    setUniform1f(program, 'u_canvasAspect', rotationAspect)
  }

  let softwareRendering = false

  function getRenderPixelRatio(): number {
    const dpr = window.devicePixelRatio || WEBGL_CORE.DEFAULT_DEVICE_PIXEL_RATIO
    return softwareRendering ? Math.min(dpr, 1) : dpr
  }

  let polygonProgram: WebGLProgram | null = null
  let baselineMarkerProgram: WebGLProgram | null = null
  let polygonVao: WebGLVertexArrayObject | null = null
  let polygonBuffer: WebGLBuffer | null = null
  let fillProgram: WebGLProgram | null = null
  let actionProcessingProgram: WebGLProgram | null = null
  let labelConflictProgram: WebGLProgram | null = null
  let activeLabelConflictIds = new Set<string>()

  /**
   * Initialize the WebGL renderer and all subsystems
   */
  function initGL(triangulatePolygon?: (points: Point[]) => number[]): void {
    try {
      const canvas = canvasRef.value
      if (!canvas) throw new Error('Canvas element is not available')
      acquireDisplayContext(displayContextOwner)
      // Without GPU acceleration every sample is rasterized on the CPU, so
      // multisampling and HiDPI backing stores make each frame far too slow.
      let context = canvas.getContext('webgl2', { stencil: true, alpha: true, failIfMajorPerformanceCaveat: true })
      softwareRendering = false
      if (!context) {
        context = canvas.getContext('webgl2', { stencil: true, alpha: true, antialias: false })
        softwareRendering = context !== null
        if (softwareRendering) {
          log.warn('WebGL is not hardware accelerated in this browser; rendering without antialiasing at reduced resolution.')
        }
      }
      if (!context) {
        releaseDisplayContext(displayContextOwner)
        throw new Error('WebGL 2 not supported')
      }
      gl = context

      resourcePool = new ResourcePool(gl)
      shaderManager = new ShaderProgramManager(gl)
      textureManager = new TextureManager(gl)
      uniformState = new UniformStateCache(gl)

      if (triangulatePolygon) {
        geometryCache = new GeometryCache(triangulatePolygon)
      }

      initShaderPrograms()

      if (!fillProgram || !resourcePool) {
        throw new Error('Required resources not initialized')
      }

      fillRenderer = new FillRenderer(gl, fillProgram, resourcePool, actionProcessingProgram, labelConflictProgram, uniformState, imageTexture)

      if (!polygonProgram) throw new Error('Polygon program not initialized')
      polygonRenderer = new PolygonRenderer(gl, polygonProgram, resourcePool, uniformState)

      thickLineRenderer = new ThickLineRenderer(gl, uniformState)
      thickLineRenderer.init()

      dashedLineRenderer = new DashedLineRenderer(gl, uniformState)
      dashedLineRenderer.init()

      selectionOverlayRenderer = new SelectionOverlayRenderer(gl, uniformState)
      selectionOverlayRenderer.init()

      readingOrderRenderer = new ReadingOrderRenderer(gl, uniformState)
      readingOrderRenderer.init()

      readingOrderRenderer.setAnimationCallback(() => {
      })
    } catch (error) {
      if (!(error instanceof DisplayLimitError)) log.error('Failed to initialize WebGL renderer:', error)
      throw error
    }
  }

  /**
   * Initialize all shader programs and WebGL resources
   */
  function initShaderPrograms(): void {
    if (!gl || !shaderManager) return

    const imageVsSource = `#version 300 es
      in vec2 a_position; in vec2 a_uv; out vec2 v_uv;
      uniform vec2 u_scale; uniform vec2 u_offset; uniform float u_zoom; uniform vec2 u_rotation; uniform float u_canvasAspect;
      uniform vec2 u_resolution; uniform vec2 u_pixelOffset; uniform vec2 u_shadowExpand;
      void main() {
        vec2 pos = (a_position * u_zoom) + u_offset;
        vec2 scaled = pos * u_scale;
        vec2 clip = vec2(
          scaled.x * u_rotation.x - (scaled.y * u_rotation.y) / u_canvasAspect,
          scaled.x * u_rotation.y * u_canvasAspect + scaled.y * u_rotation.x
        );
        vec2 pixelSize = 2.0 / u_resolution;
        vec2 expand = vec2(
          a_position.x * u_shadowExpand.x * pixelSize.x,
          a_position.y * u_shadowExpand.y * pixelSize.y
        );
        vec2 clipExpand = vec2(
          expand.x * u_rotation.x - (expand.y * u_rotation.y) / u_canvasAspect,
          expand.x * u_rotation.y * u_canvasAspect + expand.y * u_rotation.x
        );
        vec2 clipOffset = vec2(
          (u_pixelOffset.x * 2.0) / u_resolution.x,
          (-u_pixelOffset.y * 2.0) / u_resolution.y
        );
        gl_Position = vec4(clip + clipOffset + clipExpand, 0.0, 1.0);
        v_uv = a_uv;
      }`
    const imageFsSource = `#version 300 es
      precision highp float;
      in vec2 v_uv;
      uniform sampler2D u_tex;
      uniform float u_renderShadow;
      uniform vec4 u_shadowColor;
      uniform vec2 u_shadowBlur;
      uniform vec2 u_shadowInset;
      uniform vec2 u_shadowQuadSize;
      out vec4 outColor;

      float getRectangleShadowAlpha() {
        vec2 rectMin = u_shadowInset;
        vec2 rectMax = vec2(1.0) - u_shadowInset;
        vec2 outsideUv = max(max(rectMin - v_uv, v_uv - rectMax), vec2(0.0));
        vec2 outsidePx = outsideUv * u_shadowQuadSize;
        vec2 blur = max(u_shadowBlur, vec2(1.0));
        float normalizedDistance = length(outsidePx / blur);
        return exp(-0.5 * normalizedDistance * normalizedDistance);
      }

      void main() {
        vec4 texel = texture(u_tex, v_uv);
        outColor = u_renderShadow > 0.5
          ? vec4(u_shadowColor.rgb, getRectangleShadowAlpha() * u_shadowColor.a)
          : texel;
      }`

    imageProgram = shaderManager.registerProgram('image', imageVsSource, imageFsSource)

    const imageData = new Float32Array([-1, -1, 0, 0, 1, -1, 1, 0, -1, 1, 0, 1, -1, 1, 0, 1, 1, -1, 1, 0, 1, 1, 1, 1])
    imageVao = gl.createVertexArray()
    gl.bindVertexArray(imageVao)
    const imageBuffer = gl.createBuffer()
    gl.bindBuffer(gl.ARRAY_BUFFER, imageBuffer)
    gl.bufferData(gl.ARRAY_BUFFER, imageData, gl.STATIC_DRAW)
    const aPosImg = gl.getAttribLocation(imageProgram, 'a_position')
    const aUvImg = gl.getAttribLocation(imageProgram, 'a_uv')
    gl.enableVertexAttribArray(aPosImg)
    gl.vertexAttribPointer(aPosImg, 2, gl.FLOAT, false, 16, 0)
    gl.enableVertexAttribArray(aUvImg)
    gl.vertexAttribPointer(aUvImg, 2, gl.FLOAT, false, 16, 8)

    imageTexture = gl.createTexture()
    gl.bindTexture(gl.TEXTURE_2D, imageTexture)
    gl.texImage2D(gl.TEXTURE_2D, 0, gl.RGBA, 1, 1, 0, gl.RGBA, gl.UNSIGNED_BYTE, new Uint8Array(CANVAS_BACKGROUND))
    gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_MIN_FILTER, gl.LINEAR)
    gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_WRAP_S, gl.CLAMP_TO_EDGE)
    gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_WRAP_T, gl.CLAMP_TO_EDGE)

    const polygonVsSource = `#version 300 es
      layout(location = 0) in vec2 a_position;
      uniform vec2 u_scale; uniform vec2 u_offset; uniform float u_zoom; uniform vec2 u_rotation; uniform float u_canvasAspect;
      uniform float u_pointSize;
      void main() {
        vec2 pos = (a_position * u_zoom) + u_offset;
        vec2 scaled = pos * u_scale;
        vec2 clip = vec2(
          scaled.x * u_rotation.x - (scaled.y * u_rotation.y) / u_canvasAspect,
          scaled.x * u_rotation.y * u_canvasAspect + scaled.y * u_rotation.x
        );
        gl_Position = vec4(clip, 0.0, 1.0);
        gl_PointSize = u_pointSize;
      }`
    const polygonFsSource = `#version 300 es
      precision mediump float;
      uniform vec4 u_color;
      out vec4 outColor;
      void main() {
        vec2 edgeDistance = min(gl_PointCoord, vec2(1.0) - gl_PointCoord);
        float border = ${RENDER_SIZES.POLYGON_POINT_BORDER / RENDER_SIZES.POLYGON_POINT_SIZE};
        bool inside = min(edgeDistance.x, edgeDistance.y) >= border;
        outColor = inside ? vec4(1.0) : u_color;
      }`

    polygonProgram = shaderManager.registerProgram('polygon', polygonVsSource, polygonFsSource)
    baselineMarkerProgram = shaderManager.registerProgram('baseline-marker', polygonVsSource, `#version 300 es
      precision mediump float;
      uniform vec4 u_color;
      out vec4 outColor;
      void main() {
        if (distance(gl_PointCoord, vec2(0.5)) > 0.5) discard;
        outColor = u_color;
      }`)

    const fillVsSource = `#version 300 es
      in vec2 a_position;
      uniform vec2 u_scale; uniform vec2 u_offset; uniform float u_zoom; uniform vec2 u_rotation; uniform float u_canvasAspect;
      void main() {
        vec2 pos = (a_position * u_zoom) + u_offset;
        vec2 scaled = pos * u_scale;
        vec2 clip = vec2(
          scaled.x * u_rotation.x - (scaled.y * u_rotation.y) / u_canvasAspect,
          scaled.x * u_rotation.y * u_canvasAspect + scaled.y * u_rotation.x
        );
        gl_Position = vec4(clip, 0.0, 1.0);
      }`
    const fillFsSource = `#version 300 es
      precision mediump float; uniform vec4 u_color; out vec4 outColor;
      void main() { outColor = u_color; }`

    fillProgram = shaderManager.registerProgram('fill', fillVsSource, fillFsSource)

    const actionProcessingVsSource = `#version 300 es
      in vec2 a_position;
      out vec2 v_world;
      uniform vec2 u_scale; uniform vec2 u_offset; uniform float u_zoom; uniform vec2 u_rotation; uniform float u_canvasAspect;
      void main() {
        v_world = a_position;
        vec2 pos = (a_position * u_zoom) + u_offset;
        vec2 scaled = pos * u_scale;
        vec2 clip = vec2(
          scaled.x * u_rotation.x - (scaled.y * u_rotation.y) / u_canvasAspect,
          scaled.x * u_rotation.y * u_canvasAspect + scaled.y * u_rotation.x
        );
        gl_Position = vec4(clip, 0.0, 1.0);
      }`
    const actionProcessingFsSource = `#version 300 es
      precision highp float;
      in vec2 v_world;
      uniform sampler2D u_image;
      uniform float u_time;
      uniform float u_intensity;
      out vec4 outColor;

      const float pixelSize = 6.0;
      const float bayer8[64] = float[64](
        0.0, 48.0, 12.0, 60.0, 3.0, 51.0, 15.0, 63.0,
        32.0, 16.0, 44.0, 28.0, 35.0, 19.0, 47.0, 31.0,
        8.0, 56.0, 4.0, 52.0, 11.0, 59.0, 7.0, 55.0,
        40.0, 24.0, 36.0, 20.0, 43.0, 27.0, 39.0, 23.0,
        2.0, 50.0, 14.0, 62.0, 1.0, 49.0, 13.0, 61.0,
        34.0, 18.0, 46.0, 30.0, 33.0, 17.0, 45.0, 29.0,
        10.0, 58.0, 6.0, 54.0, 9.0, 57.0, 5.0, 53.0,
        42.0, 26.0, 38.0, 22.0, 41.0, 25.0, 37.0, 21.0
      );

      vec4 mod289(vec4 x) { return x - floor(x * (1.0 / 289.0)) * 289.0; }
      vec4 permute(vec4 x) { return mod289(((x * 34.0) + 1.0) * x); }
      vec4 taylorInvSqrt(vec4 r) { return 1.79284291400159 - 0.85373472095314 * r; }
      vec2 fade(vec2 t) { return t * t * t * (t * (t * 6.0 - 15.0) + 10.0); }

      float cnoise(vec2 p) {
        vec4 pi = floor(p.xyxy) + vec4(0.0, 0.0, 1.0, 1.0);
        vec4 pf = fract(p.xyxy) - vec4(0.0, 0.0, 1.0, 1.0);
        pi = mod289(pi);
        vec4 ix = pi.xzxz;
        vec4 iy = pi.yyww;
        vec4 fx = pf.xzxz;
        vec4 fy = pf.yyww;
        vec4 i = permute(permute(ix) + iy);
        vec4 gx = fract(i * (1.0 / 41.0)) * 2.0 - 1.0;
        vec4 gy = abs(gx) - 0.5;
        vec4 tx = floor(gx + 0.5);
        gx -= tx;
        vec2 g00 = vec2(gx.x, gy.x);
        vec2 g10 = vec2(gx.y, gy.y);
        vec2 g01 = vec2(gx.z, gy.z);
        vec2 g11 = vec2(gx.w, gy.w);
        vec4 norm = taylorInvSqrt(vec4(dot(g00, g00), dot(g01, g01), dot(g10, g10), dot(g11, g11)));
        g00 *= norm.x;
        g01 *= norm.y;
        g10 *= norm.z;
        g11 *= norm.w;
        float n00 = dot(g00, vec2(fx.x, fy.x));
        float n10 = dot(g10, vec2(fx.y, fy.y));
        float n01 = dot(g01, vec2(fx.z, fy.z));
        float n11 = dot(g11, vec2(fx.w, fy.w));
        vec2 fadeXY = fade(pf.xy);
        vec2 nX = mix(vec2(n00, n01), vec2(n10, n11), fadeXY.x);
        return 2.3 * mix(nX.x, nX.y, fadeXY.y);
      }

      float waves(vec2 p) {
        float value = 0.0;
        float amplitude = 1.0;
        for (int i = 0; i < 4; i++) {
          value += amplitude * abs(cnoise(p));
          p *= 2.6;
          amplitude *= 0.34;
        }
        return clamp(value, 0.0, 1.0);
      }

      void main() {
        vec2 imageUv = (v_world + 1.0) * 0.5;
        vec2 pixelUv = max(fwidth(imageUv) * pixelSize, 1.0 / vec2(textureSize(u_image, 0)));
        vec2 sampleUv = clamp((floor(imageUv / pixelUv) + 0.5) * pixelUv, 0.0, 1.0);
        vec3 raster = texture(u_image, sampleUv).rgb;

        float flow = waves(imageUv * 2.6 - vec2(u_time * 0.07));
        float luminance = dot(raster, vec3(0.2126, 0.7152, 0.0722));
        float blueAmount = clamp((1.0 - luminance) * 0.72 + flow * 0.62, 0.0, 1.0);
        vec3 color = mix(vec3(0.95, 0.97, 1.0), vec3(0.35, 0.55, 1.0), blueAmount);
        ivec2 cell = ivec2(mod(floor(gl_FragCoord.xy / pixelSize), 8.0));
        float threshold = bayer8[cell.y * 8 + cell.x] / 64.0 - 0.25;
        color = clamp(color + threshold * 0.25, 0.0, 1.0);
        color = floor(color * 4.0 + 0.5) / 4.0;

        outColor = vec4(color, 0.99 * u_intensity);
      }`

    actionProcessingProgram = shaderManager.registerProgram('action-processing-fill', actionProcessingVsSource, actionProcessingFsSource)

    const labelConflictFsSource = `#version 300 es
      precision mediump float;
      uniform vec4 u_baseColor;
      uniform vec4 u_stripeColor;
      out vec4 outColor;

      void main() {
        float stripePosition = mod(gl_FragCoord.x + gl_FragCoord.y, 14.0);
        float edge = max(fwidth(stripePosition), 0.75);
        float stripe = 1.0 - smoothstep(3.25 - edge, 3.25 + edge, stripePosition);
        outColor = mix(u_baseColor, u_stripeColor, stripe);
      }`

    labelConflictProgram = shaderManager.registerProgram('label-conflict-fill', fillVsSource, labelConflictFsSource)

    polygonVao = gl.createVertexArray()
    gl.bindVertexArray(polygonVao)
    polygonBuffer = gl.createBuffer()
    gl.bindBuffer(gl.ARRAY_BUFFER, polygonBuffer)
    const aPosPoly = gl.getAttribLocation(polygonProgram, 'a_position')
    gl.enableVertexAttribArray(aPosPoly)
    gl.vertexAttribPointer(aPosPoly, 2, gl.FLOAT, false, 8, 0)
  }

  /**
   * Render image
   */
  function drawImage(aspectRatioScale: Ref<AspectRatioScale> | AspectRatioScale, view: View): void {
    if (!gl || !imageProgram || !imageVao || !imageTexture) return

    const scale = 'value' in aspectRatioScale ? aspectRatioScale.value : aspectRatioScale

    if (!scale || scale.scaleX === 0 || scale.scaleY === 0 || !isFinite(scale.scaleX) || !isFinite(scale.scaleY)) {
      return
    }

    gl.bindVertexArray(null)

    gl.useProgram(imageProgram)
    gl.bindVertexArray(imageVao)
    gl.activeTexture(gl.TEXTURE0)
    gl.bindTexture(gl.TEXTURE_2D, imageTexture)
    gl.enable(gl.BLEND)
    gl.blendFunc(gl.SRC_ALPHA, gl.ONE_MINUS_SRC_ALPHA)

    setUniform2f(imageProgram, 'u_scale', scale.scaleX, scale.scaleY)
    setUniform2f(imageProgram, 'u_offset', view.offsetX, view.offsetY)
    setUniform1f(imageProgram, 'u_zoom', view.zoom)
    setUniform2f(imageProgram, 'u_resolution', gl.canvas.width, gl.canvas.height)
    setProgramRotation(imageProgram, scale)

    const displayZoom = Math.abs(view.zoom) || 1
    const imageWidthPx = Math.max(Math.abs(scale.scaleX) * displayZoom * gl.canvas.width, 1)
    const imageHeightPx = Math.max(Math.abs(scale.scaleY) * displayZoom * gl.canvas.height, 1)
    const maxBlurX = imageWidthPx * RASTER_IMAGE_SHADOW.MAX_RELATIVE_BLUR
    const maxBlurY = imageHeightPx * RASTER_IMAGE_SHADOW.MAX_RELATIVE_BLUR
    const effectiveBlurX = Math.min(RASTER_IMAGE_SHADOW.BLUR_X, maxBlurX)
    const effectiveBlurY = Math.min(RASTER_IMAGE_SHADOW.BLUR_Y, maxBlurY)
    const effectiveOffsetX = Math.min(RASTER_IMAGE_SHADOW.OFFSET_X, imageWidthPx * RASTER_IMAGE_SHADOW.MAX_RELATIVE_OFFSET)
    const effectiveOffsetY = Math.min(RASTER_IMAGE_SHADOW.OFFSET_Y, imageHeightPx * RASTER_IMAGE_SHADOW.MAX_RELATIVE_OFFSET)
    const shadowExpandX = effectiveBlurX * 2.0
    const shadowExpandY = effectiveBlurY * 2.0
    const shadowQuadWidth = imageWidthPx + shadowExpandX * 2.0
    const shadowQuadHeight = imageHeightPx + shadowExpandY * 2.0
    const shadowInsetX = shadowExpandX / shadowQuadWidth
    const shadowInsetY = shadowExpandY / shadowQuadHeight

    setUniform2f(imageProgram, 'u_pixelOffset', effectiveOffsetX, effectiveOffsetY)
    setUniform2f(imageProgram, 'u_shadowExpand', shadowExpandX, shadowExpandY)
    setUniform1f(imageProgram, 'u_renderShadow', 1.0)
    setUniform4f(imageProgram, 'u_shadowColor', 0.0, 0.0, 0.0, RASTER_IMAGE_SHADOW.ALPHA)
    setUniform2f(imageProgram, 'u_shadowBlur', effectiveBlurX, effectiveBlurY)
    setUniform2f(imageProgram, 'u_shadowInset', shadowInsetX, shadowInsetY)
    setUniform2f(imageProgram, 'u_shadowQuadSize', shadowQuadWidth, shadowQuadHeight)
    gl.drawArrays(gl.TRIANGLES, 0, 6)

    setUniform2f(imageProgram, 'u_pixelOffset', 0.0, 0.0)
    setUniform2f(imageProgram, 'u_shadowExpand', 0.0, 0.0)
    setUniform1f(imageProgram, 'u_renderShadow', 0.0)
    setUniform4f(imageProgram, 'u_shadowColor', 0.0, 0.0, 0.0, 0.0)
    setUniform2f(imageProgram, 'u_shadowBlur', 0.0, 0.0)
    setUniform2f(imageProgram, 'u_shadowInset', 0.0, 0.0)
    setUniform2f(imageProgram, 'u_shadowQuadSize', 1.0, 1.0)

    gl.drawArrays(gl.TRIANGLES, 0, 6)

    gl.disable(gl.BLEND)
    gl.bindVertexArray(null)
  }

  /**
   * Draw thick line (using ThickLineRenderer - tested and stable)
   */
  function drawThickLine(
    points: Point[],
    color: readonly number[],
    thickness: number,
    isClosed: boolean,
    aspectRatioScale: Ref<AspectRatioScale> | AspectRatioScale,
    view: View,
    cacheKey?: string
  ): void {
    if (!thickLineRenderer || points.length < 2) return

    const scale = 'value' in aspectRatioScale ? aspectRatioScale.value : aspectRatioScale

    thickLineRenderer.drawThickLine(points, color, thickness, isClosed, scale, view, cacheKey)
  }

  function getResolvedPolygonStyle(
    polygon: RenderablePolygon,
    options: { invalid?: boolean, renderPhase?: PolygonRenderPhase } = {},
    document: DocumentModel | undefined = getActiveDocument(),
    labelSet = getActiveLabelSet()
  ): ResolvedPolygonRenderStyle {
    const regionColors = renderFrameContext?.regionColors
    return resolvePolygonRenderStyle(polygon, {
      document,
      labelSet,
      regionColorCache: regionColors && regionColors.document === document && regionColors.labelSet === labelSet ? regionColors.cache : undefined,
      showPersistentFill: editorUiStore.globalSettings.showPolygonLabelFill,
      labelConflict: activeLabelConflictIds.has(polygon.id),
      ...options
    })
  }

  function drawPolygonOutline(
    polygon: RenderablePolygon,
    style: ResolvedPolygonRenderStyle,
    baseLineWidth: number,
    aspectRatioScale: Ref<AspectRatioScale> | AspectRatioScale,
    view: View,
    cacheKey?: string
  ): void {
    const scale = 'value' in aspectRatioScale ? aspectRatioScale.value : aspectRatioScale

    drawPolygonOutlineWithStyle({
      points: polygon.points,
      style,
      baseLineWidth,
      isClosed: polygon.type !== PolygonType.BASELINE,
      aspectRatioScale: scale,
      view,
      cacheKey,
      thickLineRenderer,
      dashedLineRenderer
    })
  }

  function getDiffHighlightColor(
    highlight: NonNullable<RenderState['diffHighlights']>[string] | undefined,
    alpha: number
  ): RGBA | null {
    if (!highlight) return null
    if (highlight.tone === 'added') return [0.0, 0.95, 0.32, alpha]
    if (highlight.tone === 'removed') return [1.0, 0.05, 0.05, alpha]
    return [1.0, 0.82, 0.0, alpha]
  }

  function drawDiffPolygonFills(
    renderState: RenderState,
    aspectRatioScale: Ref<AspectRatioScale> | AspectRatioScale,
    view: View,
    triangulatePolygon: (points: Point[]) => number[]
  ): void {
    if (!fillRenderer || !renderState.diffHighlights) return
    const localFillRenderer = fillRenderer
    const scale = 'value' in aspectRatioScale ? aspectRatioScale.value : aspectRatioScale
    const { visibility } = getRenderFrameContext(renderState)

    renderState.polygons.forEach((polygon) => {
      const highlight = renderState.diffHighlights?.[polygon.id]
      const fillColor = getDiffHighlightColor(highlight, 0.48)
      if (!fillColor) return
      if (polygon.type === PolygonType.BASELINE) return

      if (
        !visibilityService.shouldShowPolygon(polygon, visibility)
      ) {
        return
      }

      const triangleIndices = getCachedTriangulation(polygon, triangulatePolygon)
      if (triangleIndices.length >= 3) {
        localFillRenderer.drawFill(polygon.points, triangleIndices, fillColor, scale, view)
      }
    })
  }

  /**
   * Get triangulation with caching (if available)
   * Falls back to direct triangulation if cache is not initialized
   */
  function getCachedTriangulation(polygon: RenderablePolygon, triangulatePolygon: (points: Point[]) => number[]): number[] {
    if (geometryCache && polygon.id) {
      return geometryCache.getTriangulation(polygon.id, polygon.points)
    }
    return triangulatePolygon(polygon.points)
  }

  function getGlCanvasElement(): HTMLCanvasElement | null {
    if (!gl) return null
    return gl.canvas instanceof HTMLCanvasElement ? gl.canvas : null
  }

  /**
   * Draw hover polygons
   */
  function drawHoverPolygons(
    polygons: RenderablePolygon[],
    hoveredPolygonIndex: Ref<number>,
    selectedPolygonIndex: Ref<number>,
    aspectRatioScale: Ref<AspectRatioScale> | AspectRatioScale,
    view: View,
    triangulatePolygon: (points: Point[]) => number[],
    viewMode?: string,
    hiddenPolygonIds?: Set<string>
  ): void {
    if (!fillRenderer) return

    const scale = 'value' in aspectRatioScale ? aspectRatioScale.value : aspectRatioScale

    const tempHoverId = editorUiStore.temporaryHoverPolygonId
    let polygonToHover: RenderablePolygon | undefined

    if (tempHoverId) {
      polygonToHover = polygons.find(p => p.id === tempHoverId)
    } else if (hoveredPolygonIndex.value >= 0 && hoveredPolygonIndex.value !== selectedPolygonIndex.value) {
      polygonToHover = polygons[hoveredPolygonIndex.value]
    }

    if (!polygonToHover) return
    if (hiddenPolygonIds?.has(polygonToHover.id) || isPageFrameType(polygonToHover.type)) return

    const polygonIndex = polygons.findIndex(p => p.id === polygonToHover!.id)
    if (polygonIndex === selectedPolygonIndex.value) return

    if (!tempHoverId) {
      let shouldRenderHover = true

      const hasSelection = selectedPolygonIndex.value >= 0
      const isInViewMode = viewMode && viewMode !== 'default'

      if (polygonToHover.parentId && !isInViewMode) {
        const parentIndex = polygons.findIndex(p => p.id === polygonToHover!.parentId)
        shouldRenderHover = parentIndex === selectedPolygonIndex.value
      } else if (polygonToHover.parentId && isInViewMode && hasSelection) {
        const parentIndex = polygons.findIndex(p => p.id === polygonToHover!.parentId)
        shouldRenderHover = parentIndex === selectedPolygonIndex.value
      }

      if (!shouldRenderHover) return
    }

    const hoveredPoly = polygonToHover.points
    const triangleIndices = getCachedTriangulation(polygonToHover, triangulatePolygon)

    const polygonStyle = getResolvedPolygonStyle(polygonToHover)
    const hoverColor = withAlpha(polygonStyle.strokeColor, 0.3)

    const hoveredCell = polygonToHover.tableCell
    if (hoveredCell) {
      const crosshairColor = withAlpha(polygonStyle.strokeColor, TABLE_OVERLAY.CROSSHAIR_FILL_ALPHA)
      for (const sibling of polygons) {
        const cell = sibling.tableCell
        if (!cell || sibling.id === polygonToHover.id || cell.tableId !== hoveredCell.tableId) continue
        if (hiddenPolygonIds?.has(sibling.id) || !sharesRowOrColumn(cell, hoveredCell)) continue
        fillRenderer.drawFill(sibling.points, getCachedTriangulation(sibling, triangulatePolygon), crosshairColor, scale, view)
      }
    }

    fillRenderer.drawFill(hoveredPoly, triangleIndices, hoverColor, scale, view)
  }

  /**
   * Draw filled polygons with colors based on their labels
   */
  function drawPolygonFills(
    renderState: RenderState,
    aspectRatioScale: Ref<AspectRatioScale> | AspectRatioScale,
    view: View,
    triangulatePolygon: (points: Point[]) => number[]
  ): void {
    if (!fillRenderer) return
    if (!editorUiStore.globalSettings.showPolygonLabelFill) return
    if (renderState.confidenceHeatmap?.enabled) return
    const localFillRenderer = fillRenderer

    const scale = 'value' in aspectRatioScale ? aspectRatioScale.value : aspectRatioScale
    const document = getActiveDocument()
    const frameContext = getRenderFrameContext(renderState)
    const selectedPolygon = renderState.selectedPolygonIndex.value >= 0
      ? renderState.polygons[renderState.selectedPolygonIndex.value] ?? null
      : null
    const selectedPolylineParent = renderState.selectedPolylineIndex.value >= 0
      ? renderState.polylines[renderState.selectedPolylineIndex.value]?.parentId ?? null
      : null

    const isAncestorOfActiveSelection = (polygon: RenderablePolygon): boolean => {
      const activeSelectionParentId = selectedPolygon?.parentId ?? selectedPolylineParent
      if (!activeSelectionParentId) return false

      let currentParentId: string | undefined | null = activeSelectionParentId
      while (currentParentId) {
        if (currentParentId === polygon.id) return true
        currentParentId = renderState.polygons.find(candidate => candidate.id === currentParentId)?.parentId
      }

      return false
    }

    renderState.polygons.forEach((polygon, polygonIndex) => {
      if (polygonIndex === renderState.selectedPolygonIndex.value) {
        return
      }
      if (frameContext.selectedPolygonIds.has(polygon.id)) {
        return
      }
      if (polygon.type !== PolygonType.REGION && polygon.type !== PolygonType.TEXTLINE) {
        return
      }
      if (isAncestorOfActiveSelection(polygon)) {
        return
      }

      if (
        !visibilityService.shouldShowPolygon(polygon, frameContext.visibility)
      ) {
        return
      }

      const polygonStyle = getResolvedPolygonStyle(polygon, {}, document)
      if (!polygonStyle.persistentFill) {
        return
      }

      const triangleIndices = getCachedTriangulation(polygon, triangulatePolygon)

      if (triangleIndices.length >= 3) {
        localFillRenderer.drawFill(polygon.points, triangleIndices, polygonStyle.persistentFill, scale, view)
      }
    })
  }

  function drawTableOverlays(
    renderState: RenderState,
    aspectRatioScale: Ref<AspectRatioScale> | AspectRatioScale,
    view: View,
    triangulatePolygon: (points: Point[]) => number[]
  ): void {
    if (!fillRenderer || !dashedLineRenderer) return

    const scale = 'value' in aspectRatioScale ? aspectRatioScale.value : aspectRatioScale
    const document = getActiveDocument()
    const { visibility, hiddenPolygonIds } = getRenderFrameContext(renderState)
    const lineWidth = getLineWidth()

    for (const polygon of renderState.polygons) {
      if (!polygon.tableCell?.header && !polygon.tableGridLines) continue
      if (hiddenPolygonIds.has(polygon.id) || !visibilityService.shouldShowPolygon(polygon, visibility)) continue
      const { strokeColor } = getResolvedPolygonStyle(polygon, {}, document)

      if (polygon.tableCell?.header) {
        const triangleIndices = getCachedTriangulation(polygon, triangulatePolygon)
        fillRenderer.drawStripedFill(
          polygon.points,
          triangleIndices,
          scale,
          view,
          withAlpha(strokeColor, TABLE_OVERLAY.HEADER_FILL_ALPHA),
          withAlpha(strokeColor, TABLE_OVERLAY.HEADER_STRIPE_ALPHA)
        )
      }

      for (const line of polygon.tableGridLines ?? []) {
        dashedLineRenderer.drawDashedLine(
          line,
          withAlpha(strokeColor, TABLE_OVERLAY.GRID_LINE_ALPHA),
          lineWidth * TABLE_OVERLAY.GRID_LINE_WIDTH_MULTIPLIER,
          false,
          TABLE_OVERLAY.DASH_LENGTH,
          TABLE_OVERLAY.GAP_LENGTH,
          scale,
          view
        )
      }
    }
  }

  function drawLabelConflictFills(
    renderState: RenderState,
    aspectRatioScale: Ref<AspectRatioScale> | AspectRatioScale,
    view: View,
    triangulatePolygon: (points: Point[]) => number[]
  ): void {
    if (!fillRenderer || activeLabelConflictIds.size === 0) return

    const scale = 'value' in aspectRatioScale ? aspectRatioScale.value : aspectRatioScale
    const { visibility } = getRenderFrameContext(renderState)

    for (const polygon of renderState.polygons) {
      if (polygon.type !== PolygonType.REGION || !activeLabelConflictIds.has(polygon.id)) continue
      if (!visibilityService.shouldShowPolygon(polygon, visibility)) continue

      const triangleIndices = getCachedTriangulation(polygon, triangulatePolygon)
      fillRenderer.drawStripedFill(
        polygon.points,
        triangleIndices,
        scale,
        view,
        RENDER_COLORS.LABEL_CONFLICT_FILL,
        RENDER_COLORS.LABEL_CONFLICT_STRIPE
      )
    }
  }

  /**
   * Draw background polygons with dashed outlines.
   * These are non-selectable context elements that help users understand the annotation structure.
   *
   * In TEXTLINE mode: Regions are drawn as background
   * In WORD mode: Regions and Textlines are drawn as background
   * In GLYPH mode: Regions, Textlines and Words are drawn as background
   * In BASELINE mode: Regions and Textlines are drawn as background
   */
  function drawBackgroundPolygons(
    renderState: RenderState,
    aspectRatioScale: Ref<AspectRatioScale> | AspectRatioScale,
    view: View
  ): void {
    const viewMode = normalizeViewMode(renderState.viewMode)
    if (!viewMode || viewMode === 'default') return

    const hasSelection = renderState.selectedPolygonIndex.value >= 0 || renderState.selectedPolylineIndex.value >= 0
    if (hasSelection && viewMode !== 'frame') return

    const document = getActiveDocument()
    const { visibility } = getRenderFrameContext(renderState)

    renderState.polygons.forEach((polygon) => {
      if (
        !visibilityService.shouldRenderAsBackground(polygon, visibility)
      ) {
        return
      }

      const polygonStyle = getResolvedPolygonStyle(polygon, { renderPhase: 'background' }, document)
      drawPolygonOutline(polygon, polygonStyle, getLineWidth(), aspectRatioScale, view, polygon.id)
    })
  }

  function drawPageFrameMask(
    renderState: RenderState,
    aspectRatioScale: Ref<AspectRatioScale> | AspectRatioScale,
    view: View,
    triangulatePolygon: (points: Point[]) => number[]
  ): void {
    if (!selectionOverlayRenderer) return

    if (renderState.pageFrameDraftPoints) {
      selectionOverlayRenderer.renderOutsideMask(renderState.pageFrameDraftPoints, RENDER_ALPHA.PAGE_FRAME_DRAFT_DIM, aspectRatioScale, view, triangulatePolygon)
      return
    }

    if (normalizeViewMode(renderState.viewMode) !== 'frame') return
    const { hiddenPolygonIds } = getRenderFrameContext(renderState)
    for (const polygon of renderState.polygons) {
      if (!isPageFrameType(polygon.type) || hiddenPolygonIds.has(polygon.id)) continue
      selectionOverlayRenderer.renderOutsideMask(polygon.points, RENDER_ALPHA.PAGE_FRAME_DIM, aspectRatioScale, view, triangulatePolygon)
    }
  }

  function drawPageFrames(
    renderState: RenderState,
    aspectRatioScale: Ref<AspectRatioScale> | AspectRatioScale,
    view: View
  ): void {
    if (!thickLineRenderer || !gl) return
    const scale = 'value' in aspectRatioScale ? aspectRatioScale.value : aspectRatioScale
    const viewMode = normalizeViewMode(renderState.viewMode)
    const inFrameView = viewMode === 'frame'
    const showAsContext = (viewMode === undefined || viewMode === 'default') && editorUiStore.globalSettings.showPageFramesInHierarchy
    const { hiddenPolygonIds } = getRenderFrameContext(renderState)
    const lineWidth = getLineWidth()
    const selectedId = renderState.polygons[renderState.selectedPolygonIndex.value]?.id
    const hoveredId = editorUiStore.temporaryHoverPolygonId
      ?? renderState.polygons[renderState.hoveredPolygonIndex.value]?.id
    const lines: LineData[] = []

    for (const polygon of renderState.polygons) {
      if (!isPageFrameType(polygon.type) || hiddenPolygonIds.has(polygon.id)) continue
      const { strokeColor } = getResolvedPolygonStyle(polygon)
      const isHovered = polygon.id === hoveredId && polygon.id !== selectedId
      if (!inFrameView && !showAsContext && !isHovered) continue
      const color = inFrameView || isHovered ? strokeColor : withAlpha(strokeColor, RENDER_ALPHA.PAGE_FRAME_CONTEXT)
      if (!inFrameView || isHovered) {
        lines.push({ points: polygon.points, color, thickness: lineWidth * (isHovered ? 2 : 1), isClosed: true })
      }
    }

    if (lines.length === 0) return
    gl.enable(gl.BLEND)
    gl.blendFunc(gl.SRC_ALPHA, gl.ONE_MINUS_SRC_ALPHA)
    thickLineRenderer.drawMultipleThickLines(lines, scale, view)
    gl.disable(gl.BLEND)
  }

  /**
   * Draw auto-parent indicator during Textline/Baseline creation in view modes.
   * Shows visual feedback about which parent the new element will be assigned to,
   * or what helper shape(s) will be created.
   */
  function drawAutoParentIndicator(
    renderState: RenderState,
    aspectRatioScale: Ref<AspectRatioScale> | AspectRatioScale,
    view: View,
    triangulatePolygon: (points: Point[]) => number[]
  ): void {
    if (!dashedLineRenderer || !fillRenderer) return

    const preview = renderState.autoParentPreview
    if (!preview) return

    const scale = 'value' in aspectRatioScale ? aspectRatioScale.value : aspectRatioScale

    if (preview.isExisting && preview.parentPolygon) {
      const parentPoints = preview.parentPolygon.points

      const triangleIndices = triangulatePolygon(parentPoints)
      if (triangleIndices.length >= 3) {
        fillRenderer.drawFill(
          parentPoints,
          triangleIndices,
          AUTO_PARENT_INDICATOR.EXISTING_PARENT_FILL,
          scale,
          view
        )
      }

      dashedLineRenderer.drawDashedLine(
        parentPoints,
        AUTO_PARENT_INDICATOR.EXISTING_PARENT_OUTLINE,
        AUTO_PARENT_INDICATOR.LINE_THICKNESS,
        true, // closed polygon
        AUTO_PARENT_INDICATOR.DASH_LENGTH,
        AUTO_PARENT_INDICATOR.GAP_LENGTH,
        scale,
        view
      )
    }

    if (preview.helperShapePoints && preview.helperShapePoints.length >= 3) {
      const helperPoints = preview.helperShapePoints

      const triangleIndices = triangulatePolygon(helperPoints)
      if (triangleIndices.length >= 3) {
        fillRenderer.drawFill(
          helperPoints,
          triangleIndices,
          AUTO_PARENT_INDICATOR.NEW_PARENT_FILL,
          scale,
          view
        )
      }

      dashedLineRenderer.drawDashedLine(
        helperPoints,
        AUTO_PARENT_INDICATOR.NEW_PARENT_OUTLINE,
        AUTO_PARENT_INDICATOR.LINE_THICKNESS,
        true, // closed polygon
        AUTO_PARENT_INDICATOR.DASH_LENGTH,
        AUTO_PARENT_INDICATOR.GAP_LENGTH,
        scale,
        view
      )
    }

    const helperOutlines: Array<[Point[] | undefined, RGBA]> = [
      [preview.helperTextlinePoints, AUTO_PARENT_INDICATOR.NEW_TEXTLINE_OUTLINE],
      [preview.helperWordPoints, AUTO_PARENT_INDICATOR.NEW_WORD_OUTLINE]
    ]
    for (const [helperPoints, outlineColor] of helperOutlines) {
      if (!helperPoints || helperPoints.length < 3) continue

      dashedLineRenderer.drawDashedLine(
        helperPoints,
        outlineColor,
        AUTO_PARENT_INDICATOR.LINE_THICKNESS,
        true, // closed polygon
        AUTO_PARENT_INDICATOR.DASH_LENGTH,
        AUTO_PARENT_INDICATOR.GAP_LENGTH,
        scale,
        view
      )
    }
  }

  /**
   * Draw buffer preview (expand/shrink preview)
   */
  function drawBufferPreview(
    renderState: RenderState,
    aspectRatioScale: Ref<AspectRatioScale> | AspectRatioScale,
    view: View,
    triangulatePolygon: (points: Point[]) => number[]
  ): void {
    if (!renderState.bufferPreview || !fillRenderer || !thickLineRenderer) return

    const { points, lines } = renderState.bufferPreview
    const scale = 'value' in aspectRatioScale ? aspectRatioScale.value : aspectRatioScale

    if (points.length >= 3) {
      const triangleIndices = triangulatePolygon(points)
      if (triangleIndices.length >= 3) {
        fillRenderer.drawFill(points, triangleIndices, [0.2, 0.6, 1.0, 0.3], scale, view)
      }
      thickLineRenderer.drawThickLine(points, [0.2, 0.6, 1.0, 1.0], 2.0, true, scale, view)
    }

    for (const line of lines ?? []) {
      if (line.length >= 2) thickLineRenderer.drawThickLine(line, [0.2, 0.6, 1.0, 1.0], 2.0, false, scale, view)
    }
  }

  function drawActionProcessingTargets(
    renderState: RenderState,
    aspectRatioScale: Ref<AspectRatioScale> | AspectRatioScale,
    view: View,
    triangulatePolygon: (points: Point[]) => number[]
  ): void {
    const targets = renderState.actionProcessingTargets
    if (!targets || (!targets.page && targets.polygonIds.length === 0) || !fillRenderer) return

    const scale = 'value' in aspectRatioScale ? aspectRatioScale.value : aspectRatioScale
    const timeSeconds = performance.now() / 1000
    const opacity = targets.opacity ?? 1
    const strokeColor: RGBA = [0.65, 0.78, 1.0, 0.9 * opacity]

    if (targets.page) {
      const pagePoints: Point[] = [
        { x: -1, y: 1 },
        { x: 1, y: 1 },
        { x: 1, y: -1 },
        { x: -1, y: -1 }
      ]
      fillRenderer.drawProcessingFill(pagePoints, [0, 1, 2, 0, 2, 3], scale, view, timeSeconds, opacity)
      drawThickLine(pagePoints, strokeColor, 2, true, aspectRatioScale, view)
    }

    const polygonIds = new Set(targets.polygonIds)
    for (const polygon of renderState.polygons) {
      if (!polygonIds.has(polygon.id) || polygon.points.length < 3) continue
      const triangleIndices = getCachedTriangulation(polygon, triangulatePolygon)
      fillRenderer.drawProcessingFill(polygon.points, triangleIndices, scale, view, timeSeconds, opacity)
      drawThickLine(polygon.points, strokeColor, 2, polygon.type !== PolygonType.BASELINE, aspectRatioScale, view)
    }
  }

  function drawConfidenceHeatmapPolygons(
    renderState: RenderState,
    aspectRatioScale: Ref<AspectRatioScale> | AspectRatioScale,
    view: View,
    triangulatePolygon: (points: Point[]) => number[]
  ): void {
    if (!fillRenderer) return
    if (!renderState.confidenceHeatmap?.enabled) return

    const viewMode = normalizeViewMode(renderState.viewMode)
    if (!viewMode || viewMode === 'baseline') return

    const scale = 'value' in aspectRatioScale ? aspectRatioScale.value : aspectRatioScale
    const frameContext = getRenderFrameContext(renderState)

    for (const polygon of renderState.polygons) {
      if (frameContext.hiddenPolygonIds.has(polygon.id)) continue

      const isMovingInvalid = renderState.moveState?.isMoving
        && renderState.moveState.isInvalid
        && renderState.moveState.elementId === polygon.id
      if (isMovingInvalid) continue

      const focusedType = getViewModePolygonType(viewMode)
      const shouldRender = focusedType
        ? polygon.type === focusedType
        : visibilityService.shouldShowPolygon(polygon, frameContext.visibility)

      if (!shouldRender) continue

      const confidence = computeElementConfidence({
        variants: polygon.textContentVariants,
        elementConfidence: polygon.confidence,
        mode: renderState.confidenceHeatmap.mode,
        selectedIndices: renderState.confidenceHeatmap.selectedIndices
      })
      if (confidence === undefined) continue
      const scaledConfidence = scaleConfidenceForHeatmap(
        confidence,
        renderState.confidenceHeatmap.logScale ?? true,
        renderState.confidenceHeatmap.logScaleStrength ?? 8
      )

      const triangleIndices = getCachedTriangulation(polygon, triangulatePolygon)
      if (triangleIndices.length < 3) continue

      fillRenderer.drawFill(
        polygon.points,
        triangleIndices,
        confidenceToHeatRgba(
          scaledConfidence,
          renderState.confidenceHeatmap.fillOpacity ?? 0.35
        ),
        scale,
        view
      )
    }
  }

  /**
   * Draw non-selected polygon outlines (without nodes)
   */
  function drawNonSelectedPolygonOutlines(
    renderState: RenderState,
    aspectRatioScale: Ref<AspectRatioScale> | AspectRatioScale,
    view: View
  ): void {
    if (!thickLineRenderer) return
    const document = getActiveDocument()
    const frameContext = getRenderFrameContext(renderState)
    const scale = 'value' in aspectRatioScale ? aspectRatioScale.value : aspectRatioScale
    const lineWidth = getLineWidth()
    // A page can show thousands of outlines here (word and glyph views), so
    // solid ones share a single draw call.
    const solidOutlines: LineData[] = []

    renderState.polygons.forEach((polygon, index) => {
      if (index === renderState.selectedPolygonIndex.value) {
        return
      }

      if (frameContext.selectedPolygonIds.has(polygon.id)) {
        return
      }

      if (
        !visibilityService.shouldShowNonSelectedPolygon(polygon, frameContext.visibility)
      ) {
        return
      }

      const polygonStyle = getResolvedPolygonStyle(polygon, {}, document)
      const diffColor = getDiffHighlightColor(renderState.diffHighlights?.[polygon.id], 1)
      if (diffColor) {
        polygonStyle.strokeColor = diffColor
        polygonStyle.nodeColor = diffColor
        polygonStyle.strokeWidthMultiplier = Math.max(polygonStyle.strokeWidthMultiplier, 1.9)
      }

      if (polygonStyle.strokePattern !== 'solid') {
        drawPolygonOutline(polygon, polygonStyle, lineWidth, aspectRatioScale, view, polygon.id)
        return
      }
      solidOutlines.push({
        points: polygon.points,
        color: polygonStyle.strokeColor,
        thickness: lineWidth * polygonStyle.strokeWidthMultiplier,
        isClosed: polygon.type !== PolygonType.BASELINE
      })
    })

    thickLineRenderer.drawMultipleThickLines(solidOutlines, scale, view)
  }

  /**
   * Draw multi-selected polygon fills with label colors.
   */
  function drawMultiSelectedPolygonFills(
    renderState: RenderState,
    aspectRatioScale: Ref<AspectRatioScale> | AspectRatioScale,
    view: View,
    triangulatePolygon: (points: Point[]) => number[]
  ): void {
    if (!fillRenderer || !renderState.selectedPolygonIds.value.length) return
    const localFillRenderer = fillRenderer

    const scale = 'value' in aspectRatioScale ? aspectRatioScale.value : aspectRatioScale
    const document = getActiveDocument()
    const frameContext = getRenderFrameContext(renderState)

    const focusedPolygon = renderState.selectedPolygonIndex.value >= 0
      ? renderState.polygons[renderState.selectedPolygonIndex.value]
      : null

    renderState.polygons.forEach((polygon) => {
      if (!frameContext.selectedPolygonIds.has(polygon.id)) return
      if (focusedPolygon && polygon.id === focusedPolygon.id) return

      if (
        !visibilityService.shouldShowPolygon(polygon, frameContext.visibility)
      ) {
        return
      }

      const polygonStyle = getResolvedPolygonStyle(polygon, {}, document)
      const color = withAlpha(polygonStyle.strokeColor, RENDER_ALPHA.FILL_MULTI_SELECTED)
      const triangleIndices = getCachedTriangulation(polygon, triangulatePolygon)

      if (triangleIndices.length >= 3) {
        localFillRenderer.drawFill(polygon.points, triangleIndices, color, scale, view)
      }
    })
  }

  /**
   * Draw multi-selected polygon outlines (thicker), without nodes.
   */
  function drawMultiSelectedPolygonOutlines(
    renderState: RenderState,
    aspectRatioScale: Ref<AspectRatioScale> | AspectRatioScale,
    view: View
  ): void {
    if (!renderState.selectedPolygonIds.value.length) return
    const document = getActiveDocument()
    const frameContext = getRenderFrameContext(renderState)

    renderState.polygons.forEach((polygon) => {
      if (!frameContext.selectedPolygonIds.has(polygon.id)) return

      if (
        !visibilityService.shouldShowPolygon(polygon, frameContext.visibility)
      ) {
        return
      }

      const polygonStyle = getResolvedPolygonStyle(polygon, {}, document)
      // Multi-selected shapes can be moved together, so keep this path dynamic.
      drawPolygonOutline(polygon, polygonStyle, getLineWidth() * 1.4, aspectRatioScale, view)
    })
  }

  /**
   * Draw selected polygon outline and current drawing elements (without nodes)
   */
  function drawSelectedPolygonOutline(
    renderState: RenderState,
    aspectRatioScale: Ref<AspectRatioScale> | AspectRatioScale,
    view: View,
    triangulatePolygon: (points: Point[]) => number[]
  ): void {
    let polygonIndexToDraw = renderState.selectedPolygonIndex.value

    if (polygonIndexToDraw < 0 && renderState.selectedPolylineIndex.value >= 0) {
      const selectedPolyline = renderState.polylines[renderState.selectedPolylineIndex.value]
      if (selectedPolyline && selectedPolyline.parentId) {
        polygonIndexToDraw = renderState.polygons.findIndex(p => p.id === selectedPolyline.parentId)
      }
    }

    if (polygonIndexToDraw >= 0 && polygonIndexToDraw < renderState.polygons.length) {
      const selectedPolygon = renderState.polygons[polygonIndexToDraw]
      if (!selectedPolygon) return

      const { visibility } = getRenderFrameContext(renderState)

      if (
        visibilityService.shouldShowPolygon(selectedPolygon, visibility)
      ) {
        const isMovingInvalid = renderState.moveState?.isMoving
          && renderState.moveState.isInvalid
          && renderState.moveState.elementId === selectedPolygon.id
        const document = getActiveDocument()
        const polygonStyle = getResolvedPolygonStyle(selectedPolygon, { invalid: isMovingInvalid }, document)
        drawPolygonOutline(selectedPolygon, polygonStyle, getLineWidth(), aspectRatioScale, view)

        if (isMovingInvalid && fillRenderer && selectedPolygon.type !== PolygonType.BASELINE) {
          const scale = 'value' in aspectRatioScale ? aspectRatioScale.value : aspectRatioScale
          const triangleIndices = getCachedTriangulation(selectedPolygon, triangulatePolygon)
          if (triangleIndices.length >= 3) {
            fillRenderer.drawInvalidFill(selectedPolygon.points, triangleIndices, scale, view)
          }
        }
      }
    }
  }

  /**
   * Draw polygon nodes (for selected polygons and current polygon)
   */
  function drawPolygonNodes(renderState: RenderState, aspectRatioScale: Ref<AspectRatioScale> | AspectRatioScale, view: View): void {
    if (!polygonRenderer) return

    const scale = 'value' in aspectRatioScale ? aspectRatioScale.value : aspectRatioScale
    const document = getActiveDocument()

    const isPolylineSelected = renderState.selectedPolylineIndex.value >= 0
    if (renderState.selectedPolygonIndex.value >= 0 && !isPolylineSelected) {
      const selectedPolygon = renderState.polygons[renderState.selectedPolygonIndex.value]
      const nodeColor = selectedPolygon
        ? getResolvedPolygonStyle(selectedPolygon, {}, document).nodeColor
        : undefined

      polygonRenderer.drawPolygonNodes(
        renderState.polygons,
        renderState.selectedPolygonIndex.value,
        scale,
        view,
        renderState.hoveredNodeIndex.value,
        renderState.draggedNodeInfo,
        renderState.isInvalidPosition.value,
        nodeColor,
        getVertexSizeMultiplier(),
        renderState.selectedPolygonNodes?.polygonId === selectedPolygon?.id
          ? renderState.selectedPolygonNodes?.nodeIndices
          : undefined
      )
    }

    if (renderState.currentPolygonPoints.length > 0) {
      polygonRenderer.drawCurrentPolygon(
        renderState.currentPolygonPoints,
        renderState.isInvalidPosition.value,
        scale,
        view,
        getVertexSizeMultiplier()
      )
    }

    if (renderState.rectanglePreviewPoints?.length && renderState.rectanglePreviewPoints.length > 0) {
      drawRectanglePreviewNodes(renderState, scale, view)
    }
  }

  /**
   * Helper for rectangle preview (can be optimized similarly)
   */
  function drawRectanglePreviewNodes(renderState: RenderState, scale: AspectRatioScale, view: View): void {
    if (!gl || !polygonProgram || !polygonVao || !polygonBuffer || !resourcePool || !renderState.rectanglePreviewPoints) return

    const color = renderState.isInvalidPosition.value
      ? RENDER_COLORS.POLYGON_PREVIEW_INVALID_RED
      : RENDER_COLORS.RECTANGLE_PREVIEW_YELLOW
    const pointCount = renderState.rectanglePreviewPoints.length

    const nodeData = resourcePool.getFloat32Array('rect-preview', pointCount * 2)

    for (let i = 0; i < pointCount; i++) {
      const point = renderState.rectanglePreviewPoints[i]
      if (!point) continue
      nodeData[i * 2] = point.x
      nodeData[i * 2 + 1] = point.y
    }

    gl.useProgram(polygonProgram)
    gl.bindVertexArray(polygonVao)
    setUniform2f(polygonProgram, 'u_scale', scale.scaleX, scale.scaleY)
    setUniform2f(polygonProgram, 'u_offset', view.offsetX, view.offsetY)
    setUniform1f(polygonProgram, 'u_zoom', view.zoom)
    setProgramRotation(polygonProgram, scale)
    setUniform1f(polygonProgram, 'u_pointSize', RENDER_SIZES.POLYGON_POINT_SIZE * getVertexSizeMultiplier())
    setUniform4f(polygonProgram, 'u_color', color[0], color[1], color[2], color[3])

    gl.bindBuffer(gl.ARRAY_BUFFER, polygonBuffer)
    gl.bufferData(gl.ARRAY_BUFFER, nodeData.subarray(0, pointCount * 2), gl.DYNAMIC_DRAW)
    gl.drawArrays(gl.POINTS, 0, pointCount)
  }

  /** A narrow white halo keeps baselines readable over the scan without a dark outline. */
  function drawBaselineStroke(
    points: Point[], color: RGBA, selected: boolean,
    aspectRatioScale: Ref<AspectRatioScale> | AspectRatioScale, view: View,
    cacheKey?: string, width = getLineWidth()
  ): void {
    if (!gl) return
    gl.enable(gl.BLEND)
    gl.blendFunc(gl.SRC_ALPHA, gl.ONE_MINUS_SRC_ALPHA)
    if (selected) {
      drawThickLine(points, withAlpha(color, BASELINE_STYLE.SELECTION_HALO_ALPHA),
        width + BASELINE_STYLE.SELECTION_HALO_EXTRA_WIDTH, false, aspectRatioScale, view, cacheKey)
    }
    // Halo and core share cached vertices; only color and screen-space width change.
    drawThickLine(points, selected ? BASELINE_STYLE.WHITE : BASELINE_STYLE.HALO,
      width + BASELINE_STYLE.HALO_EXTRA_WIDTH, false, aspectRatioScale, view, cacheKey)
    drawThickLine(points, color, width, false, aspectRatioScale, view, cacheKey)
    gl.disable(gl.BLEND)
  }

  /** Round, outlined handles distinguish an open baseline from a polygon. */
  function drawBaselineMarkers(
    points: Point[], color: RGBA, size: number,
    aspectRatioScale: Ref<AspectRatioScale> | AspectRatioScale, view: View
  ): void {
    if (!gl || !baselineMarkerProgram || !polygonVao || !polygonBuffer || points.length === 0) return
    const program = baselineMarkerProgram
    const context = gl
    const scale = 'value' in aspectRatioScale ? aspectRatioScale.value : aspectRatioScale
    gl.useProgram(program)
    gl.bindVertexArray(polygonVao)
    setUniform2f(program, 'u_scale', scale.scaleX, scale.scaleY)
    setUniform2f(program, 'u_offset', view.offsetX, view.offsetY)
    setUniform1f(program, 'u_zoom', view.zoom)
    setProgramRotation(program, scale)
    gl.bindBuffer(gl.ARRAY_BUFFER, polygonBuffer)
    gl.bufferData(gl.ARRAY_BUFFER, new Float32Array(points.flatMap(p => [p.x, p.y])), gl.DYNAMIC_DRAW)

    const draw = (markerColor: RGBA, markerSize: number) => {
      setUniform4f(program, 'u_color', ...markerColor)
      setUniform1f(program, 'u_pointSize', markerSize * getVertexSizeMultiplier())
      context.drawArrays(context.POINTS, 0, points.length)
    }
    draw(BASELINE_STYLE.WHITE, size)
    draw(color, size - BASELINE_STYLE.HANDLE_BORDER)
    draw(BASELINE_STYLE.WHITE, BASELINE_STYLE.HANDLE_CENTER_SIZE)
  }

  /**
   * Draw polylines
   */
  function drawPolylines(renderState: RenderState, aspectRatioScale: Ref<AspectRatioScale> | AspectRatioScale, view: View): void {
    if (!gl || !polygonProgram || !polygonVao || !polygonBuffer) return

    if (renderState.currentPolylinePoints && renderState.currentPolylinePoints.length > 0) {
      let color: RGBA
      if (renderState.isInvalidPosition.value) {
        color = RENDER_COLORS.INVALID_RED
      } else {
        color = RENDER_COLORS.ACTIVE_VIOLET_BASELINE
      }

      drawBaselineStroke(renderState.currentPolylinePoints, color, true, aspectRatioScale, view)

      if (
        renderState.polylinePreviewPoint
        && renderState.polylinePreviewPoint.x !== null
        && renderState.polylinePreviewPoint.y !== null
        && renderState.currentPolylinePoints.length > 0
      ) {
        const lastPoint = renderState.currentPolylinePoints[renderState.currentPolylinePoints.length - 1]
        if (lastPoint) {
          const previewLine = [lastPoint, { x: renderState.polylinePreviewPoint.x, y: renderState.polylinePreviewPoint.y }]
          const previewColor = renderState.isInvalidPosition.value
            ? RENDER_COLORS.POLYLINE_PREVIEW_INVALID_RED
            : RENDER_COLORS.POLYLINE_PREVIEW_VIOLET
          drawBaselineStroke(previewLine, previewColor, false, aspectRatioScale, view)
        }
      }

      drawBaselineMarkers(renderState.currentPolylinePoints, color,
        BASELINE_STYLE.HANDLE_SIZE, aspectRatioScale, view)
    }

    const frameContext = getRenderFrameContext(renderState)
    const normalizedViewMode = normalizeViewMode(renderState.viewMode)
    const shouldHeatmapBaselines = renderState.confidenceHeatmap?.enabled && normalizedViewMode === 'baseline'

    renderState.polylines.forEach((polyline, index) => {
      const shouldShowPolyline = shouldHeatmapBaselines
        ? !frameContext.hiddenPolylineIds.has(polyline.id)
        : visibilityService.shouldShowPolyline(polyline, frameContext.visibility)

      if (!shouldShowPolyline) {
        return
      }

      let color: RGBA
      const isMultiSelected = frameContext.selectedPolylineIds.has(polyline.id)
      const isMovingInvalid = renderState.moveState?.isMoving
        && renderState.moveState.isInvalid
        && renderState.moveState.elementId === polyline.id
      if (isMovingInvalid) {
        color = [1.0, 0.2, 0.2, 1.0]
      } else if (index === renderState.selectedPolylineIndex.value || isMultiSelected) {
        color = RENDER_COLORS.SELECTED_BLUE
      } else if (shouldHeatmapBaselines) {
        const confidence = computeElementConfidence({
          variants: [],
          elementConfidence: polyline.confidence,
          mode: renderState.confidenceHeatmap?.mode ?? 'average',
          selectedIndices: renderState.confidenceHeatmap?.selectedIndices ?? []
        })
        const scaledConfidence = confidence === undefined
          ? undefined
          : scaleConfidenceForHeatmap(
              confidence,
              renderState.confidenceHeatmap?.logScale ?? true,
              renderState.confidenceHeatmap?.logScaleStrength ?? 8
            )
        color = scaledConfidence === undefined
          ? RENDER_COLORS.ACTIVE_VIOLET_BASELINE
          : confidenceToHeatRgba(scaledConfidence, 0.9)
      } else {
        color = RENDER_COLORS.ACTIVE_VIOLET_BASELINE
      }

      const diffColor = getDiffHighlightColor(renderState.diffHighlights?.[polyline.id], 1)
      if (diffColor) {
        color = diffColor
      }

      const isSelected = index === renderState.selectedPolylineIndex.value || isMultiSelected
      const isHovered = index === renderState.hoveredPolylineIndex.value && !isSelected
      const isInvalidDrag = renderState.polylineDraggedNodeInfo?.isDragging
        && renderState.polylineDraggedNodeInfo.polylineIndex === index
        && renderState.isInvalidPosition.value
      const markerColor = isInvalidDrag ? RENDER_COLORS.INVALID_RED : color
      // Reuse the same cached geometry for casing and color passes.
      const cacheKey = index === renderState.selectedPolylineIndex.value || isMovingInvalid
        ? undefined
        : polyline.id
      const width = getLineWidth() * (diffColor ? 2.1 : 1)
      drawBaselineStroke(polyline.points, markerColor, isSelected, aspectRatioScale, view,
        cacheKey, isHovered ? Math.max(width, RENDER_THICKNESS.POLYLINE_HOVER) : width)

      if (index === renderState.selectedPolylineIndex.value) {
        drawBaselineMarkers(polyline.points, markerColor,
          BASELINE_STYLE.HANDLE_SIZE, aspectRatioScale, view)
        const hoveredNodeIndex = renderState.hoveredPolylineNodeIndex?.value ?? -1
        const hoveredPoint = polyline.points[hoveredNodeIndex]
        if (hoveredPoint) {
          const hoverColor = isInvalidDrag ? RENDER_COLORS.INVALID_RED : RENDER_COLORS.PREVIEW_PINK
          drawBaselineMarkers([hoveredPoint], hoverColor,
            BASELINE_STYLE.HOVER_HANDLE_SIZE, aspectRatioScale, view)
        }
      }
    })
  }

  /**
   * Draw selection overlay using our SelectionOverlayRenderer
   */
  function drawMultiLevelSelectionOverlay(
    polygons: RenderablePolygon[],
    selectedPolygonIndex: Ref<number>,
    aspectRatioScale: Ref<AspectRatioScale> | AspectRatioScale,
    view: View,
    triangulatePolygon: (points: Point[]) => number[]
  ): void {
    if (!selectionOverlayRenderer) return

    const scale = 'value' in aspectRatioScale ? aspectRatioScale.value : aspectRatioScale

    const cachedTriangulate = (points: Point[]): number[] => {
      const polygon = polygons.find(p => p.points === points)
      if (polygon && polygon.id && geometryCache) {
        return geometryCache.getTriangulation(polygon.id, points)
      }
      return triangulatePolygon(points)
    }

    selectionOverlayRenderer.renderSelectionOverlay(polygons, selectedPolygonIndex, scale, view, cachedTriangulate)
  }

  /**
   * Draw preview nodes
   */
  function drawPreviewNodes(renderState: RenderState, aspectRatioScale: Ref<AspectRatioScale> | AspectRatioScale, view: View): void {
    if (!gl || !polygonProgram || !polygonVao || !polygonBuffer) return
    const previewNodePosition = renderState.previewNodePosition
    if (!previewNodePosition) return

    const scale = 'value' in aspectRatioScale ? aspectRatioScale.value : aspectRatioScale
    const selectedPolygon = renderState.polygons[renderState.selectedPolygonIndex.value]
    const color = renderState.isInvalidPosition.value
      ? RENDER_COLORS.INVALID_RED
      : selectedPolygon
        ? getResolvedPolygonStyle(selectedPolygon).nodeColor
        : RENDER_COLORS.SELECTED_BLUE

    gl.useProgram(polygonProgram)
    gl.bindVertexArray(polygonVao)
    setUniform2f(polygonProgram, 'u_scale', scale.scaleX, scale.scaleY)
    setUniform2f(polygonProgram, 'u_offset', view.offsetX, view.offsetY)
    setUniform1f(polygonProgram, 'u_zoom', view.zoom)
    setProgramRotation(polygonProgram, scale)
    setUniform4f(
      polygonProgram,
      'u_color',
      color[0], color[1], color[2], color[3]
    )
    setUniform1f(polygonProgram, 'u_pointSize', RENDER_SIZES.SELECTED_POINT_SIZE * getVertexSizeMultiplier())

    const previewData = new Float32Array([previewNodePosition.x, previewNodePosition.y])
    gl.bindBuffer(gl.ARRAY_BUFFER, polygonBuffer)
    gl.bufferData(gl.ARRAY_BUFFER, previewData, gl.DYNAMIC_DRAW)
    gl.drawArrays(gl.POINTS, 0, 1)

    setUniform1f(polygonProgram, 'u_pointSize', RENDER_SIZES.PREVIEW_POINT_SIZE * getVertexSizeMultiplier())
  }

  /**
   * Draw polyline preview nodes
   */
  function drawPolylinePreviewNodes(
    polylinePreviewNodePosition: Point | null | undefined,
    aspectRatioScale: Ref<AspectRatioScale> | AspectRatioScale,
    view: View
  ): void {
    if (!gl || !polygonProgram || !polygonVao || !polygonBuffer || !polylinePreviewNodePosition) return

    drawBaselineMarkers([polylinePreviewNodePosition], RENDER_COLORS.ACTIVE_VIOLET_BASELINE,
      BASELINE_STYLE.HANDLE_SIZE, aspectRatioScale, view)
  }

  /**
   * Draw red fill for current polygon when in invalid position
   */
  function drawInvalidPolygonFill(
    renderState: RenderState,
    aspectRatioScale: Ref<AspectRatioScale> | AspectRatioScale,
    view: View,
    triangulatePolygon: (points: Point[]) => number[]
  ): void {
    if (!fillRenderer || !renderState.currentPolygonPoints || renderState.currentPolygonPoints.length < 3) {
      return
    }

    if (!renderState.isInvalidPosition.value) {
      return
    }

    const scale = 'value' in aspectRatioScale ? aspectRatioScale.value : aspectRatioScale
    const triangleIndices = triangulatePolygon(renderState.currentPolygonPoints)

    fillRenderer.drawInvalidFill(renderState.currentPolygonPoints, triangleIndices, scale, view)
  }

  /**
   * Draw red fill for current rectangle when in invalid position
   */
  function drawInvalidRectangleFill(
    renderState: RenderState,
    aspectRatioScale: Ref<AspectRatioScale> | AspectRatioScale,
    view: View
  ): void {
    if (!fillRenderer || !renderState.rectanglePreviewPoints || renderState.rectanglePreviewPoints.length < 4) {
      return
    }

    if (!renderState.isInvalidPosition.value) {
      return
    }

    const scale = 'value' in aspectRatioScale ? aspectRatioScale.value : aspectRatioScale

    const triangleIndices = WEBGL_GEOMETRY.RECTANGLE_TRIANGLE_INDICES

    fillRenderer.drawInvalidFill(renderState.rectanglePreviewPoints, triangleIndices, scale, view)
  }

  /**
   * Draw current polygon being created and its preview
   */
  function drawCurrentPolygonAndPreview(
    renderState: RenderState,
    aspectRatioScale: Ref<AspectRatioScale> | AspectRatioScale,
    view: View
  ): void {
    const lineWidth = getLineWidth()

    if (renderState.currentPolygonPoints.length > 0) {
      let color: RGBA
      if (renderState.isInvalidPosition.value) {
        color = RENDER_COLORS.INVALID_RED
      } else {
        color = RENDER_COLORS.ACTIVE_YELLOW_POLYGON
      }

      drawThickLine(renderState.currentPolygonPoints, color, lineWidth, false, aspectRatioScale, view)

      if (renderState.previewPoint.x !== null && renderState.previewPoint.y !== null) {
        const lastPoint = renderState.currentPolygonPoints[renderState.currentPolygonPoints.length - 1]
        if (lastPoint) {
          const previewColor = renderState.isInvalidPosition.value
            ? RENDER_COLORS.POLYGON_PREVIEW_INVALID_RED
            : RENDER_COLORS.POLYGON_PREVIEW_YELLOW
          drawThickLine(
            [lastPoint, { x: renderState.previewPoint.x, y: renderState.previewPoint.y }],
            previewColor,
            lineWidth,
            false,
            aspectRatioScale,
            view
          )
        }
      }
    }

    if (renderState.rectanglePreviewPoints && renderState.rectanglePreviewPoints.length > 0) {
      let color: RGBA
      if (renderState.isInvalidPosition.value) {
        color = RENDER_COLORS.POLYGON_PREVIEW_INVALID_RED
      } else {
        color = RENDER_COLORS.RECTANGLE_PREVIEW_YELLOW
      }
      drawThickLine(renderState.rectanglePreviewPoints, color, lineWidth, true, aspectRatioScale, view)
    }
  }

  /**
   * Draw cut shape preview (line, polygon, or rectangle)
   */
  function drawCutPreview(
    renderState: RenderState,
    aspectRatioScale: Ref<AspectRatioScale> | AspectRatioScale,
    view: View,
    triangulatePolygon: (points: Point[]) => number[]
  ): void {
    if (!renderState.isCutDrawingActive) return

    const scale = 'value' in aspectRatioScale ? aspectRatioScale.value : aspectRatioScale
    const cutMode = renderState.cutMode

    let points: Point[] | undefined
    if (cutMode === 'rectangle') {
      points = renderState.cutRectanglePoints
    } else if (cutMode === 'polygon') {
      points = renderState.cutPolygonPoints
    } else {
      points = renderState.cutLinePoints
    }

    if (!points || points.length === 0) return

    const isInvalid = renderState.isInvalidPosition.value
    const outlineColor = isInvalid ? RENDER_COLORS.CUT_PREVIEW_INVALID : RENDER_COLORS.CUT_PREVIEW_OUTLINE

    if (cutMode === 'rectangle' && fillRenderer && points.length >= 3) {
      const triangleIndices = triangulatePolygon(points)
      if (triangleIndices.length > 0) {
        const fillColor = isInvalid ? RENDER_COLORS.INVALID_FILL_RED : RENDER_COLORS.CUT_PREVIEW_FILL
        fillRenderer.drawInvalidFill(points, triangleIndices, scale, view, fillColor)
      }
    }

    const isClosed = cutMode === 'rectangle'
    drawThickLine(points, outlineColor, RENDER_THICKNESS.PREVIEW_OUTLINE, isClosed, aspectRatioScale, view)

    if (cutMode !== 'rectangle'
      && renderState.cutPreviewPoint
      && renderState.cutPreviewPoint.x !== null
      && renderState.cutPreviewPoint.y !== null) {
      const lastPoint = points[points.length - 1]
      if (lastPoint) {
        const previewColor = isInvalid ? RENDER_COLORS.CUT_PREVIEW_INVALID : RENDER_COLORS.CUT_PREVIEW_OUTLINE
        drawThickLine(
          [lastPoint, { x: renderState.cutPreviewPoint.x, y: renderState.cutPreviewPoint.y }],
          previewColor,
          RENDER_THICKNESS.PREVIEW_OUTLINE,
          false,
          aspectRatioScale,
          view
        )
      }
    }

    if (cutMode !== 'rectangle' && gl && polygonProgram && polygonVao && polygonBuffer) {
      gl.useProgram(polygonProgram)
      gl.bindVertexArray(polygonVao)
      setUniform2f(polygonProgram, 'u_scale', scale.scaleX, scale.scaleY)
      setUniform2f(polygonProgram, 'u_offset', view.offsetX, view.offsetY)
      setUniform1f(polygonProgram, 'u_zoom', view.zoom)
      setProgramRotation(polygonProgram, scale)
      setUniform1f(polygonProgram, 'u_pointSize', RENDER_SIZES.POLYGON_POINT_SIZE * getVertexSizeMultiplier())
      setUniform4f(polygonProgram, 'u_color', outlineColor[0], outlineColor[1], outlineColor[2], outlineColor[3])

      const pointsData = new Float32Array(points.flatMap(p => [p.x, p.y]))
      gl.bindBuffer(gl.ARRAY_BUFFER, polygonBuffer)
      gl.bufferData(gl.ARRAY_BUFFER, pointsData, gl.DYNAMIC_DRAW)
      gl.drawArrays(gl.POINTS, 0, points.length)
    }
  }

  /**
   * Main draw function - orchestrates all rendering (exact same order as original)
   */
  function draw(
    renderState: RenderState,
    aspectRatioScale: Ref<AspectRatioScale> | AspectRatioScale,
    view: View,
    triangulatePolygon: (points: Point[]) => number[]
  ): void {
    if (!gl) return

    renderFrameContext = createRenderFrameContext(renderState)
    activeLabelConflictIds = renderFrameContext.labelConflictIds

    const dpr = getRenderPixelRatio()
    const canvas = getGlCanvasElement()
    if (!canvas) return
    const { clientWidth, clientHeight } = canvas
    const displayWidth = Math.round(clientWidth * dpr)
    const displayHeight = Math.round(clientHeight * dpr)
    if (gl.canvas.width !== displayWidth || gl.canvas.height !== displayHeight) {
      gl.canvas.width = displayWidth
      gl.canvas.height = displayHeight
    }
    gl.viewport(WEBGL_CORE.VIEWPORT_ORIGIN_X, WEBGL_CORE.VIEWPORT_ORIGIN_Y, gl.canvas.width, gl.canvas.height)
    gl.clearColor(...WEBGL_CORE.DEFAULT_CLEAR_COLOR)
    gl.clear(gl.COLOR_BUFFER_BIT)

    drawImage(aspectRatioScale, view)
    drawPageFrameMask(renderState, aspectRatioScale, view, triangulatePolygon)

    drawAutoParentIndicator(renderState, aspectRatioScale, view, triangulatePolygon)

    drawInvalidPolygonFill(renderState, aspectRatioScale, view, triangulatePolygon)
    drawInvalidRectangleFill(renderState, aspectRatioScale, view)
    drawCurrentPolygonAndPreview(renderState, aspectRatioScale, view)

    drawCutPreview(renderState, aspectRatioScale, view, triangulatePolygon)

    drawBufferPreview(renderState, aspectRatioScale, view, triangulatePolygon)

    drawHoverPolygons(
      renderState.polygons,
      renderState.hoveredPolygonIndex,
      renderState.selectedPolygonIndex,
      aspectRatioScale,
      view,
      triangulatePolygon,
      renderState.viewMode,
      renderFrameContext.hiddenPolygonIds
    )

    if (renderState.showReadingOrderOverlay && renderState.readingOrderData && readingOrderRenderer) {
      const scale = 'value' in aspectRatioScale ? aspectRatioScale.value : aspectRatioScale
      const canvas = gl.canvas as HTMLCanvasElement
      readingOrderRenderer.draw(
        renderState.readingOrderData,
        scale,
        view,
        canvas.width,
        canvas.height
      )
    }

    if (renderState.showRelationsOverlay && renderState.relationData && readingOrderRenderer) {
      const scale = 'value' in aspectRatioScale ? aspectRatioScale.value : aspectRatioScale
      const canvas = gl.canvas as HTMLCanvasElement
      readingOrderRenderer.draw(
        {
          arrows: renderState.relationData.segments,
          groupBounds: [],
          orderNumbers: []
        },
        scale,
        view,
        canvas.width,
        canvas.height
      )
    }

    drawBackgroundPolygons(renderState, aspectRatioScale, view)
    drawConfidenceHeatmapPolygons(renderState, aspectRatioScale, view, triangulatePolygon)
    drawDiffPolygonFills(renderState, aspectRatioScale, view, triangulatePolygon)
    drawPolygonFills(renderState, aspectRatioScale, view, triangulatePolygon)
    drawLabelConflictFills(renderState, aspectRatioScale, view, triangulatePolygon)
    drawTableOverlays(renderState, aspectRatioScale, view, triangulatePolygon)
    drawActionProcessingTargets(renderState, aspectRatioScale, view, triangulatePolygon)

    drawNonSelectedPolygonOutlines(renderState, aspectRatioScale, view)
    drawPageFrames(renderState, aspectRatioScale, view)
    drawMultiSelectedPolygonFills(renderState, aspectRatioScale, view, triangulatePolygon)
    drawMultiSelectedPolygonOutlines(renderState, aspectRatioScale, view)

    let overlayPolygonIndex = renderState.selectedPolygonIndex.value

    if (renderState.selectedPolylineIndex.value >= 0 && overlayPolygonIndex < 0) {
      const selectedPolyline = renderState.polylines[renderState.selectedPolylineIndex.value]
      if (selectedPolyline && selectedPolyline.parentId) {
        overlayPolygonIndex = renderState.polygons.findIndex(p => p.id === selectedPolyline.parentId)
      }
    }

    if (overlayPolygonIndex >= 0 && !isPageFrameType(renderState.polygons[overlayPolygonIndex]?.type)) {
      drawMultiLevelSelectionOverlay(
        renderState.polygons,
        { value: overlayPolygonIndex } as Ref<number>,
        aspectRatioScale,
        view,
        triangulatePolygon
      )
    }

    drawSelectedPolygonOutline(renderState, aspectRatioScale, view, triangulatePolygon)
    // Keep baseline selection feedback above polygon fills and focus overlays.
    if (!renderState.hideBaselines) {
      drawPolylines(renderState, aspectRatioScale, view)
    }
    drawPolygonNodes(renderState, aspectRatioScale, view)
    drawPreviewNodes(renderState, aspectRatioScale, view)
    if (!renderState.hideBaselines) {
      drawPolylinePreviewNodes(renderState.polylinePreviewNodePosition, aspectRatioScale, view)
    }
  }

  /**
   * Image loading functions
   */
  function updateTexture(img: HTMLImageElement, originalSize: ImageSize, original = false): void {
    if (!gl || !imageTexture) return

    const width = img.naturalWidth
    const height = img.naturalHeight
    const maxTextureSize = gl.getParameter(gl.MAX_TEXTURE_SIZE) as number
    let source: TexImageSource = img
    let resizedCanvas: HTMLCanvasElement | null = null

    try {
      // Large scans can exceed the GPU's per-dimension texture limit. Resize
      // only the display raster; page coordinates retain the original size.
      if (width > maxTextureSize || height > maxTextureSize) {
        const scale = maxTextureSize / Math.max(width, height)
        resizedCanvas = document.createElement('canvas')
        resizedCanvas.width = Math.max(1, Math.floor(width * scale))
        resizedCanvas.height = Math.max(1, Math.floor(height * scale))
        const context = resizedCanvas.getContext('2d')
        if (!context) throw new Error('Unable to resize raster image for WebGL')
        context.imageSmoothingEnabled = true
        context.imageSmoothingQuality = 'high'
        context.drawImage(img, 0, 0, resizedCanvas.width, resizedCanvas.height)
        source = resizedCanvas
      }

      const rollback = reserveRasterMemory(gl, resizedCanvas?.width ?? width, resizedCanvas?.height ?? height, !original)
      try {
        gl.bindTexture(gl.TEXTURE_2D, imageTexture)
        gl.pixelStorei(gl.UNPACK_FLIP_Y_WEBGL, true)
        gl.texImage2D(gl.TEXTURE_2D, 0, gl.RGBA, gl.RGBA, gl.UNSIGNED_BYTE, source)
        gl.generateMipmap(gl.TEXTURE_2D)
        gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_MIN_FILTER, gl.LINEAR_MIPMAP_LINEAR)
        gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_MAG_FILTER, gl.LINEAR)
        if (gl.getError() !== 0) throw new Error('The graphics device could not allocate the image. Close another image view and retry.')
      } catch (error) {
        rollback()
        throw error
      }

      imageSize.value = { ...originalSize }
    } finally {
      // Release the temporary CPU-side bitmap after the GPU upload.
      if (resizedCanvas) {
        resizedCanvas.width = 0
        resizedCanvas.height = 0
      }
    }
  }

  async function loadAndRender(src: string, options?: EditorImageOptions): Promise<void> {
    const sequence = imageLoadSequence + 1
    imageLoadSequence = sequence
    imageLoadController?.abort()
    imageLoadController = new AbortController()
    const { image, originalSize } = await loadEditorImage(src, { ...options, signal: imageLoadController.signal })
    if (sequence !== imageLoadSequence) return
    updateTexture(image, originalSize, options?.original)
  }

  function renderFrame(
    renderState: RenderState,
    aspectRatioScale: Ref<AspectRatioScale> | AspectRatioScale,
    view: View,
    triangulatePolygon: (points: Point[]) => number[]
  ): void {
    if (!gl) return

    framesUntilLineCachePrune--
    if (framesUntilLineCachePrune <= 0) {
      const activeGeometryIds = new Set<string>()
      for (const polygon of renderState.polygons) activeGeometryIds.add(polygon.id)
      for (const polyline of renderState.polylines) activeGeometryIds.add(polyline.id)
      thickLineRenderer?.pruneGeometryCache(activeGeometryIds)
      dashedLineRenderer?.pruneGeometryCache(activeGeometryIds)
      framesUntilLineCachePrune = 120
    }

    const dpr = getRenderPixelRatio()
    const canvas = getGlCanvasElement()
    if (!canvas) return
    const { clientWidth, clientHeight } = canvas
    const displayWidth = Math.round(clientWidth * dpr)
    const displayHeight = Math.round(clientHeight * dpr)
    if (gl.canvas.width !== displayWidth || gl.canvas.height !== displayHeight) {
      gl.canvas.width = displayWidth
      gl.canvas.height = displayHeight
    }
    gl.viewport(WEBGL_CORE.VIEWPORT_ORIGIN_X, WEBGL_CORE.VIEWPORT_ORIGIN_Y, gl.canvas.width, gl.canvas.height)

    gl.clearColor(...WEBGL_CORE.DEFAULT_CLEAR_COLOR)
    gl.clear(gl.COLOR_BUFFER_BIT)

    draw(renderState, aspectRatioScale, view, triangulatePolygon)
  }

  function stopRenderLoop(): void {
    if (animationFrameId) {
      cancelAnimationFrame(animationFrameId)
      animationFrameId = null
    }
  }

  /**
   * Start reading order animation loop
   */
  function startReadingOrderAnimation(): void {
    readingOrderRenderer?.startAnimation()
  }

  /**
   * Stop reading order animation loop
   */
  function stopReadingOrderAnimation(): void {
    readingOrderRenderer?.stopAnimation()
  }

  /**
   * Cleanup function
   */
  function cleanup(): void {
    imageLoadSequence += 1
    imageLoadController?.abort()
    if (gl) releaseRasterMemory(gl)
    releaseDisplayContext(displayContextOwner)
    stopRenderLoop()

    fillRenderer?.cleanup()
    polygonRenderer?.cleanup()
    thickLineRenderer?.cleanup()
    dashedLineRenderer?.cleanup()
    selectionOverlayRenderer?.cleanup()
    readingOrderRenderer?.cleanup()

    shaderManager?.cleanup()
    textureManager?.cleanup()
    resourcePool?.cleanup()
    uniformState?.clear()
    renderFrameContext = null

    if (geometryCache) {
      geometryCache.clear()
      geometryCache = null
    }

    if (gl) {
      if (polygonBuffer) {
        gl.deleteBuffer(polygonBuffer)
        polygonBuffer = null
      }

      if (imageVao) {
        gl.deleteVertexArray(imageVao)
        imageVao = null
      }

      if (polygonVao) {
        gl.deleteVertexArray(polygonVao)
        polygonVao = null
      }

      if (imageTexture) {
        gl.deleteTexture(imageTexture)
        imageTexture = null
      }

      gl.getExtension('WEBGL_lose_context')?.loseContext()
      gl = null
    }

    fillRenderer = null
    polygonRenderer = null
    thickLineRenderer = null
    dashedLineRenderer = null
    selectionOverlayRenderer = null
    readingOrderRenderer = null
    shaderManager = null
    textureManager = null
    resourcePool = null
    uniformState = null
    imageProgram = null
    polygonProgram = null
    baselineMarkerProgram = null
    fillProgram = null
    actionProcessingProgram = null
    labelConflictProgram = null
    activeLabelConflictIds = new Set()
  }

  onBeforeUnmount(() => {
    cleanup()
  })

  return {
    gl: () => gl,
    imageSize,

    initGL,

    renderFrame,
    stopRenderLoop,

    startReadingOrderAnimation,
    stopReadingOrderAnimation,

    loadAndRender,

    invalidateGeometry: (polygonId: string) => {
      if (geometryCache) {
        geometryCache.invalidate(polygonId)
      }
      thickLineRenderer?.invalidateGeometry(polygonId)
      dashedLineRenderer?.invalidateGeometry(polygonId)
    },
    invalidateMultipleGeometry: (polygonIds: string[]) => {
      if (geometryCache) {
        geometryCache.invalidateMultiple(polygonIds)
      }
      for (const polygonId of polygonIds) {
        thickLineRenderer?.invalidateGeometry(polygonId)
        dashedLineRenderer?.invalidateGeometry(polygonId)
      }
    },
    clearGeometryCache: () => {
      if (geometryCache) {
        geometryCache.clear()
      }
      thickLineRenderer?.clearGeometryCache()
      dashedLineRenderer?.clearGeometryCache()
    },
    pruneGeometryCache: (activePolygonIds: Set<string>) => {
      if (geometryCache) {
        geometryCache.pruneStaleEntries(activePolygonIds)
      }
    },
    getGeometryCacheStats: () => {
      if (!geometryCache) return null
      const stats = geometryCache.getStats()
      return { size: stats.size, version: stats.version }
    },

    cleanup
  }
}
