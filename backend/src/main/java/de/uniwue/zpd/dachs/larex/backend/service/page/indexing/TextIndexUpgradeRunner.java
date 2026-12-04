package de.uniwue.zpd.dachs.larex.backend.service.page.indexing;

import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

@Component
public class TextIndexUpgradeRunner {

    private final PageFilterIndexService pageFilterIndexService;

    public TextIndexUpgradeRunner(PageFilterIndexService pageFilterIndexService) {
        this.pageFilterIndexService = pageFilterIndexService;
    }

    @EventListener(ApplicationReadyEvent.class)
    public void reindexLegacyTextRows() {
        pageFilterIndexService.rebuildLegacyTextIndex();
    }
}
