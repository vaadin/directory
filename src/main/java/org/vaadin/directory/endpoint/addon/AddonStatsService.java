package org.vaadin.directory.endpoint.addon;

import com.vaadin.directory.backend.service.AuditLogService;
import com.vaadin.directory.backend.service.ComponentService;
import com.vaadin.directory.backend.util.GoogleAnalytics;
import com.vaadin.directory.entity.directory.Component;
import org.springframework.cache.annotation.Cacheable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.vaadin.directory.store.Store;

import java.util.List;
import java.util.Map;

/**
 * Cached add-on statistics. Kept separate from {@link AddonEndpoint} so the endpoint can run its
 * ownership check before these cached lookups: a {@code @Cacheable} hit returns before the method
 * body, so an access check inside a cached method would be skipped.
 */
@Service
public class AddonStatsService {

    private final ComponentService service;
    private final AuditLogService logService;
    private final GoogleAnalytics analyticsService;
    private final Store store;

    AddonStatsService(ComponentService service,
                      AuditLogService logService,
                      GoogleAnalytics analyticsService,
                      Store store) {
        this.service = service;
        this.logService = logService;
        this.analyticsService = analyticsService;
        this.store = store;
    }

    @Cacheable(value = "cache24h", key = "'installsExact' + #addon")
    public Integer getAddonInstallCountExact(String addon) {
        return store.getAddonInstallTotal(addon);
    }

    @Transactional(readOnly = true)
    @Cacheable(value = "cache24h", key = "'maven' +#addonUrl")
    public Long getAddonMavenDownloadCount(String addonUrl) {
        Component c = service.getComponentByUrl(addonUrl).orElse(null);
        if (c != null) return logService.getUIMavenInstallCount(c);
        return 0L;
    }

    @Transactional(readOnly = true)
    @Cacheable(value = "cache24h", key = "'visits' + #days + '_' + #addonUrl")
    public List<Long> getVisits(int days, String addonUrl) {
        Component c = service.getComponentByUrl(addonUrl).orElse(null);
        if (c != null) return analyticsService.getDailyStats(days,"component/"+addonUrl);
        return List.of();
    }

    @Transactional(readOnly = true)
    @Cacheable(value = "cache24h", key = "'countries' + #days + '_' + #addonUrl")
    public Map<String, Long> getCountries(int days, String addonUrl) {
        Component c = service.getComponentByUrl(addonUrl).orElse(null);
        if (c != null) return analyticsService.getTopCountries(days,"component/"+addonUrl);
        return Map.of();
    }
}
