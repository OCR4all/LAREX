import type { ImageType } from './image'
import type { UserProfile } from './index'

export type ProjectData = {
  id: string
  name: string
  description: string
  tags: string[]
  created: string
  updated: string
  pageCount: number
  completedPageCount: number
  completionPercentage: number
  inReviewPageCount?: number
  isStarred: boolean
  storageUsedBytes: number
  storageUsedFormatted: string
  locked: boolean
  lockedReason: string | null
  codecId?: string | null
  labelSetId?: string | null
  dictionaryId?: string | null
  tagSetId?: string | null
  normalizationProfileId?: string | null
  validationRulesetId?: string | null
  virtualKeyboardId?: string | null
  allowCodecOverride?: boolean
  allowDictionaryOverride?: boolean
  allowVirtualKeyboardOverride?: boolean
  allowLabelSetOverride?: boolean
  allowTagSetOverride?: boolean
  allowNormalizationProfileOverride?: boolean
  allowValidationRulesetOverride?: boolean
  defaultGtIndex?: number | null
  defaultRecognitionIndices?: number[] | null
  outputRetentionDays?: number | null
  primaryImageVariant?: string | null
  reviewRequired?: boolean
  capabilities?: {
    canEdit: boolean
    canShare: boolean
    canDelete: boolean
    canDeletePages: boolean
    canUpload: boolean
    canExportPackage: boolean
    canExecuteActions: boolean
    canManageActions: boolean
    canChangePageState: boolean
    canReviewPages: boolean
    canEditPageName: boolean
    canEditPageDescription: boolean
    canEditPageTags: boolean
  }
}

export type ResolvedTag = {
  id: string
  label: string
  color: string | null
}

export type ConflictInfo = {
  conflictId: string
  conflictType: 'IMAGE_VARIANT_EXISTS' | 'XML_FILE_EXISTS'
  existingFileName: string
  newFileName: string
  newFilePath: string | null
  conflictTimestamp: string
  pageId: string
  pageName: string
  details: {
    existingFileSize: string | null
    newFileSize: string | null
    existingFileModified: string | null
    newFileModified: string | null
  }
}

export type PageIndexingStatus = 'NOT_APPLICABLE' | 'UNINDEXED' | 'INDEXING' | 'INDEXED'
export type PageWorkflowState = 'OPEN' | 'IN_REVIEW' | 'DONE'
export type PageWorkflowAction = 'SUBMIT' | 'APPROVE' | 'REQUEST_CHANGES' | 'WITHDRAW' | 'MARK_DONE' | 'REOPEN'
export type PageWorkflowEventAction = PageWorkflowAction | 'ASSIGNMENT_SYNC'

export type PageWorkflowEvent = {
  id: string
  action: PageWorkflowEventAction
  fromState: PageWorkflowState
  toState: PageWorkflowState
  actorUserId: string | null
  actor: UserProfile | null
  comment: string | null
  created: string
}

export type TextConfidenceStats = {
  min: number
  max: number
  mean: number
  median: number
  count: number
}

export type Page = {
  id: string
  name: string
  description: string
  tags: string[]
  resolvedTags: ResolvedTag[] | null
  created: string
  updated: string
  xmlFileCount: number
  imageCount: number
  workflowState: PageWorkflowState
  changesRequested?: boolean
  reviewSubmittedByUserId?: string | null
  locked?: boolean
  lockedReason?: string | null
  thumbnailUrl?: string | null
  indexingStatus?: PageIndexingStatus
  sortOrder?: number | null
  projectOrderPosition?: number
  textConfidence?: TextConfidenceStats | null
  imageVariants?: Array<{
    imageType?: ImageType | null
    id: string
    fileName: string
    variant?: string | null
    linked?: boolean
  }>
}

export type ExportPageRef = Pick<Page, 'id' | 'name' | 'imageVariants'>

export type ExportFormat = 'PAGE_XML' | 'ALTO_XML' | 'FINE_READER_XML' | 'HOCR' | 'TXT' | 'PDF' | 'DOCX' | 'TEI' | 'CSV' | 'XLSX'
export type TextLevel = 'PAGE' | 'REGION' | 'TEXT_LINE'
export type SpreadsheetProfile = 'PAGE_METADATA' | 'TAGS' | 'REGIONS' | 'TABLES'
export type PdfProfile = 'SEARCHABLE' | 'IMAGES_ONLY' | 'TEXT_PAGES' | 'PDFA_SEARCHABLE'
export type TeiProfile = 'STANDARD' | 'LAYOUT'
export type ExportDialogMode = 'page' | 'project' | 'basic' | 'package'
export type ProjectActionScope = 'all' | 'selection'

export type ImageVariantSelection = {
  mode: 'GLOBAL' | 'PER_PAGE'
  variant?: string
  pageVariants?: Record<string, string>
  fallbackImage: boolean
}

export type DocxOptions = {
  preserveLineBreaks: boolean
  forcePageBreaks: boolean
  includeImageNames: boolean
  markUnclearWords: boolean
  unclearConfidenceThreshold: number
}

export type ExportDialogResult = {
  format: ExportFormat | null
  targetPageXmlVersion: string
  includePageDelimiters: boolean
  textLevel: TextLevel
  textVariantIndex?: number
  textFallback: boolean
  pdfProfile: PdfProfile
  teiProfile: TeiProfile
  spreadsheetProfiles: SpreadsheetProfile[]
  docxOptions: DocxOptions
  imageVariantSelection?: ImageVariantSelection
  includeXmlHistory: boolean
  includeImages: boolean
  embeddedOutputs: Array<{
    format: Exclude<ExportFormat, 'PAGE_XML'>
    includePageDelimiters?: boolean
    textLevel?: TextLevel
    textVariantIndex?: number
    textFallback?: boolean
    pdfProfile?: PdfProfile
    teiProfile?: TeiProfile
    spreadsheetProfiles?: SpreadsheetProfile[]
    docxOptions?: DocxOptions
    imageVariantSelection?: ImageVariantSelection
  }>
}
