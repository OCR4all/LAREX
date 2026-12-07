import type { ExportDialogMode, ExportDialogResult, ExportPageRef, ImageVariantSelection } from '@/types/project-page'
import type { PreparedDownloadTarget } from '@/composables/use-background-downloads'

type SlideoverInstance<T> = { result: Promise<T> }
type ExportDialogResultWithDownload = ExportDialogResult & { downloadTarget?: PreparedDownloadTarget }
export type ExportTargetSlideover = { open: (props: Record<string, unknown>) => SlideoverInstance<ExportDialogResultWithDownload | null> }
export type ConfirmSlideover = { open: (props: Record<string, unknown>) => SlideoverInstance<boolean> }

export function useProjectExportDialog(exportTargetSlideover: ExportTargetSlideover, confirmSlideover: ConfirmSlideover) {
  async function requestExportOptions(
    mode: ExportDialogMode,
    options: {
      suggestedBaseName?: string
      suggestedFileName?: string
      prepareDownload?: (suggestedName: string) => Promise<PreparedDownloadTarget | null>
      imageVariantPages?: ExportPageRef[]
      initialImageVariantSelection?: ImageVariantSelection
    } = {}
  ): Promise<ExportDialogResultWithDownload | null> {
    const selector = exportTargetSlideover.open({
      mode,
      suggestedBaseName: options.suggestedBaseName,
      suggestedFileName: options.suggestedFileName,
      prepareDownload: options.prepareDownload,
      imageVariantPages: options.imageVariantPages,
      initialImageVariantSelection: options.initialImageVariantSelection,
      title: mode === 'page'
        ? 'Export Page'
        : mode === 'project'
          ? 'Export Converted Output'
          : mode === 'basic'
            ? 'Export Project'
            : 'Export LAREX Package',
      description: mode === 'page'
        ? 'Choose the page export format and options.'
        : mode === 'project'
          ? 'Choose the converted output format and options.'
          : mode === 'basic'
            ? 'Create a flat zip with XML files and, optionally, image variants using original filenames.'
            : 'Create a structured package for transfer to another LAREX instance without data loss.',
      initialTargetVersion: PAGE_XML_PRIMARY_VERSION,
      confirmLabel: mode === 'package' ? 'Export LAREX Package' : 'Export'
    })

    const result = await selector.result
    if (!result) return null

    const normalizedFormat = normalizeExportFormat(result.format)
    const normalizedTargetVersion = normalizePageXmlVersion(result.targetPageXmlVersion)
    const confirmedTarget = await confirmLegacyPageXmlVersion(normalizedTargetVersion)
    if (!confirmedTarget) return null

    return {
      ...result,
      format: normalizedFormat,
      targetPageXmlVersion: confirmedTarget,
      textLevel: normalizeTextLevel(result.textLevel),
      textVariantIndex: Number.isFinite(result.textVariantIndex) ? result.textVariantIndex : undefined,
      pdfProfile: normalizePdfProfile(result.pdfProfile),
      teiProfile: normalizeTeiProfile(result.teiProfile),
      spreadsheetProfiles: normalizeSpreadsheetProfiles(result.spreadsheetProfiles),
      docxOptions: normalizeDocxOptions(result.docxOptions),
      embeddedOutputs: result.embeddedOutputs.flatMap((output) => {
        const format = normalizeExportFormat(output.format)
        if (!format || format === 'PAGE_XML') return []
        return [{
          format,
          includePageDelimiters: output.includePageDelimiters,
          textLevel: normalizeTextLevel(output.textLevel),
          textVariantIndex: Number.isFinite(output.textVariantIndex) ? output.textVariantIndex : undefined,
          textFallback: output.textFallback,
          pdfProfile: normalizePdfProfile(output.pdfProfile),
          teiProfile: normalizeTeiProfile(output.teiProfile),
          spreadsheetProfiles: normalizeSpreadsheetProfiles(output.spreadsheetProfiles),
          docxOptions: normalizeDocxOptions(output.docxOptions),
          imageVariantSelection: output.imageVariantSelection
        }]
      })
    }
  }

  async function confirmLegacyPageXmlVersion(selectedVersion: string): Promise<string | null> {
    if (selectedVersion === PAGE_XML_PRIMARY_VERSION) return selectedVersion

    const confirmation = confirmSlideover.open({
      title: 'Confirm Legacy PAGE XML Export',
      message: 'Exporting to an older PAGE XML schema may drop data that only PAGE 2024 can hold. LAREX lists every change it makes: in a notice for single pages, and in the archive for projects. Continue anyway?',
      confirmLabel: 'Export anyway',
      confirmColor: 'warning',
      confirmIcon: 'i-lucide-triangle-alert'
    })
    return await confirmation.result ? selectedVersion : null
  }

  return { requestExportOptions }
}
