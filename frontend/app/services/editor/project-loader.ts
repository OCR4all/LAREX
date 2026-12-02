import type { ImageType } from '@/types/image'
import type { PageData, ImageVariant, XmlFile } from '@/stores/editor/types'
import type { ResolvedTag, PageIndexingStatus, PageWorkflowState, TextConfidenceStats } from '@/types/project-page'

export interface PageImageVariantPreviewResponse {
  imageType?: ImageType | null
  id: string
  fileName: string
  variant?: string | null
}

export interface PageResponse {
  id: string
  name: string
  thumbnail?: string
  thumbnailUrl?: string
  tags?: string[]
  resolvedTags?: ResolvedTag[] | null
  locked?: boolean
  lockedReason?: string | null
  workflowState?: PageWorkflowState
  changesRequested?: boolean
  reviewSubmittedByUserId?: string | null
  imageCount?: number
  xmlFileCount?: number
  indexingStatus?: PageIndexingStatus
  imageVariants?: PageImageVariantPreviewResponse[]
  sortOrder?: number | null
  textConfidence?: TextConfidenceStats | null
}

/** Slim page listing from `GET /api/projects/{id}/pages/summaries`. */
export interface PageSummaryResponse {
  id: string
  name: string
  sortOrder: number | null
  workflowState: PageWorkflowState
  changesRequested?: boolean
  reviewSubmittedByUserId?: string | null
  locked: boolean
  lockedReason: string | null
}

/** Pages accepted by `POST /api/projects/{id}/pages/by-ids` in one request. */
export const MAX_PAGES_BY_IDS = 1000

/**
 * Pages explicitly known to have no images cannot be opened in the editor.
 * Keep partial/legacy responses whose image count is unknown so callers can
 * still enrich them from the page endpoints.
 */
export function canOpenPageInEditor(page: { imageCount?: number, imageVariants?: readonly unknown[] }): boolean {
  return (page.imageVariants?.length ?? 0) > 0 || page.imageCount !== 0
}

function projectAnnotationContext(projectId: string, pageId: string) {
  return {
    mode: 'PROJECT' as const,
    basePath: `/api/projects/${projectId}/pages/${pageId}/annotations`,
    createAllowed: true
  }
}

interface ImageResponse {
  imageType?: ImageType | null
  id: string
  fileName: string
  filePath: string
  variant: string
  baseName: string
  thumbnailPath?: string
  sourceKind?: 'MANAGED' | 'REMOTE'
  sourceHost?: string | null
  remoteUrl?: string | null
}

interface XmlResponse {
  id: string
  fileName: string
  schema: string
  schemaVersion?: string
  variant?: string
}

/**
 * Create skeleton PageData[] from PageResponse[] with no extra API calls.
 * Skeleton pages include preview-ready imageVariants (from page list response) and empty xmlFiles.
 * Pages explicitly reported as image-less are omitted because the editor cannot open them.
 */
export function createSkeletonPageData(
  pages: PageResponse[],
  options?: { projectId?: string, projectName?: string }
): PageData[] {
  return pages.filter(canOpenPageInEditor).map(page => ({
    imageVariants: (page.imageVariants ?? []).map(img => ({
      id: img.id,
      // Bounded display images; the renderer retains original dimensions from response metadata.
      url: options?.projectId ? `/api/projects/${options.projectId}/pages/images/${img.id}/presentation?size=detail` : '',
      fileName: img.fileName,
      type: img.variant || undefined,
      imageType: img.imageType,
      label: img.variant || img.fileName
    })),
    id: page.id,
    projectId: options?.projectId ?? '',
    projectName: options?.projectName,
    label: page.name,
    thumbnail: page.thumbnailUrl ?? undefined,
    xmlFiles: [],
    tags: page.tags ?? [],
    resolvedTags: page.resolvedTags ?? null,
    sortOrder: page.sortOrder ?? null,
    textConfidence: page.textConfidence ?? null,
    locked: page.locked ?? false,
    lockedReason: page.lockedReason ?? null,
    workflowState: page.workflowState ?? 'OPEN',
    changesRequested: page.changesRequested ?? false,
    reviewSubmittedByUserId: page.reviewSubmittedByUserId ?? null,
    imageCount: page.imageCount ?? 0,
    xmlFileCount: page.xmlFileCount ?? 0,
    indexingStatus: page.indexingStatus ?? 'NOT_APPLICABLE',
    annotationContext: options?.projectId ? projectAnnotationContext(options.projectId, page.id) : undefined
  }))
}

/**
 * Load full data (images + XML metadata) for a single page.
 * Returns the enriched PageData with imageVariants and xmlFiles populated.
 */
export async function loadSinglePageData(projectId: string, page: PageResponse | PageData): Promise<PageData> {
  const pageName = 'name' in page ? page.name : page.label

  const [images, xmlFiles] = await Promise.all([
    $fetch<ImageResponse[]>(`/api/projects/${projectId}/pages/${page.id}/images`),
    $fetch<XmlResponse[]>(`/api/projects/${projectId}/pages/${page.id}/xml`)
  ])

  const firstImageWithThumbnail = images.find(img => img.thumbnailPath)
  const fallbackImage = images[0]
  const thumbnailSource = firstImageWithThumbnail ?? fallbackImage
  const thumbnailUrl = thumbnailSource
    ? `/api/projects/${projectId}/pages/images/${thumbnailSource.id}/presentation?size=thumbnail`
    : undefined

  const imageVariants: ImageVariant[] = images.map(img => ({
    id: img.id,
    url: `/api/projects/${projectId}/pages/images/${img.id}/presentation?size=detail`,
    fileName: img.fileName,
    type: img.variant || undefined,
    imageType: img.imageType,
    label: img.variant || img.fileName,
    linkedHost: img.sourceKind === 'REMOTE' ? img.sourceHost ?? 'remote source' : null,
    linkedUrl: img.sourceKind === 'REMOTE' ? safeExternalUrl(img.remoteUrl) : null
  }))

  const mappedXmlFiles: XmlFile[] = xmlFiles.map(xml => ({
    id: xml.id,
    fileName: xml.fileName,
    schema: xml.schema as XmlFile['schema'],
    schemaVersion: xml.schemaVersion,
    variant: xml.variant
  }))

  return {
    id: page.id,
    projectId,
    label: pageName,
    thumbnail: thumbnailUrl,
    imageVariants,
    xmlFiles: mappedXmlFiles,
    tags: page.tags ?? [],
    resolvedTags: page.resolvedTags ?? null,
    sortOrder: page.sortOrder ?? null,
    textConfidence: page.textConfidence ?? null,
    locked: page.locked ?? false,
    lockedReason: page.lockedReason ?? null,
    workflowState: page.workflowState ?? 'OPEN',
    changesRequested: page.changesRequested ?? false,
    reviewSubmittedByUserId: page.reviewSubmittedByUserId ?? null,
    indexingStatus: page.indexingStatus ?? 'NOT_APPLICABLE',
    annotationContext: projectAnnotationContext(projectId, page.id)
  }
}

export async function loadProjectPages(
  projectId: string,
  pages: PageResponse[],
  selectedPageIds?: string[]
): Promise<PageData[]> {
  const pagesToLoad = selectedPageIds && selectedPageIds.length > 0
    ? pages.filter(p => selectedPageIds.includes(p.id))
    : pages

  const pageDataPromises = pagesToLoad
    .filter(canOpenPageInEditor)
    .map(page => loadSinglePageData(projectId, page))

  return await Promise.all(pageDataPromises)
}

function safeExternalUrl(url: string | null | undefined): string | null {
  if (!url) return null
  try {
    const parsed = new URL(url)
    return parsed.protocol === 'https:' || parsed.protocol === 'http:' ? parsed.href : null
  } catch {
    return null
  }
}
