package org.vaadin.directory.endpoint.addon;

import com.vaadin.directory.backend.service.ComponentService;
import com.vaadin.directory.backend.service.UserInfoService;
import com.vaadin.directory.entity.directory.Component;
import com.vaadin.flow.server.auth.AnonymousAllowed;
import com.vaadin.hilla.Endpoint;
import com.vaadin.hilla.EndpointInvocationException.EndpointForbiddenException;
import com.vaadin.hilla.Nonnull;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.cache.Cache;
import org.springframework.cache.CacheManager;
import org.springframework.cache.annotation.Cacheable;
import org.springframework.transaction.annotation.Transactional;
import org.vaadin.directory.UrlConfig;
import org.vaadin.directory.Util;
import org.vaadin.directory.security.CurrentUser;
import org.vaadin.directory.discussion.AddonInfoService;
import org.vaadin.directory.store.Store;

import java.util.List;
import java.util.Map;
import java.util.Optional;

@Endpoint
@AnonymousAllowed
public class AddonEndpoint implements AddonInfoService {

    private static final String USER_NOT_LOGGED_IN = "(not logged in)";
    private final UserInfoService userNameService;
    private final ComponentService service;
    private final Store store;
    private final AddonStatsService statsService;
    private final CurrentUser currentUser;
    private final CacheManager cacheManager;
    private UrlConfig urlConfig;

    AddonEndpoint(@Autowired ComponentService service,
                  @Autowired UserInfoService userNameService,
                  @Autowired Store store,
                  @Autowired AddonStatsService statsService,
                  @Autowired UrlConfig urlConfig,
                  @Autowired CurrentUser currentUser,
                  @Autowired CacheManager cacheManager) {
        this.service = service;
        this.userNameService = userNameService;
        this.store = store;
        this.urlConfig = urlConfig;
        this.statsService = statsService;
        this.currentUser = currentUser;
        this.cacheManager = cacheManager;
    }

    /**
     * The current user's screen name resolved server-side from the security context (populated by
     * {@code HaasAuthFilter}), or empty when the request is anonymous. Endpoints must derive the
     * user from here rather than trusting a client-supplied parameter.
     */
    private Optional<String> currentUser() {
        return currentUser.screenName();
    }

    @Transactional(readOnly = true)
    @Cacheable(value = "cache5m", key = "'addon' + #urlIdentifier + '_' + @currentUser.screenNameOrAnon()")
    public Addon getAddon(String urlIdentifier) {
        // Ownership (which gates the "Edit" link) is decided from the server-side session identity,
        // never from a client-supplied name. Anonymous requests own nothing.
        Optional<Component> maybeComponent = service.getComponentByUrl(urlIdentifier);
        if (maybeComponent.isEmpty()) {
            return null;
        }
        Component component = maybeComponent.get();
        return createAddon(component, isOwner(component));
    }

    private boolean isOwner(Component component) {
        return currentUser().flatMap(name ->
                        userNameService.findByScreenName(name).stream().findFirst())
                .map(id -> id.longValue() == component.getOwner().getId())
                .orElse(false);
    }

    /**
     * Stats are only visible to the add-on author. Throws 403 for anonymous users, other users and
     * unknown add-ons. Must be called outside any {@code @Cacheable} method, see {@link AddonStatsService}.
     */
    private void requireOwner(String urlIdentifier) throws EndpointForbiddenException {
        boolean owner = urlIdentifier != null && service.getComponentByUrl(urlIdentifier)
                .map(this::isOwner)
                .orElse(false);
        if (!owner) {
            throw new EndpointForbiddenException("Stats are only available to the add-on author");
        }
    }

    private Addon createAddon(Component c, boolean canEdit) {
        Addon a = new Addon(c, this.urlConfig, this.store);
        // Ownership is exposed as an explicit flag; the frontend renders the Edit button from it
        // (rather than smuggling an "Edit" link into the generic links list). The edit URL is built
        // server-side from the configured base so it is correct per environment.
        a.setCanEdit(canEdit);
        a.setEditUrl(urlConfig.getComponentEditBaseUrl() + c.getUrlIdentifier());
        String name = Util.getNameOrGitHubId(c.getOwner(), this.userNameService);
        a.setAuthor(name);
        String image = this.userNameService.getImageforId(c.getOwner().getId());
        a.setAuthorImage(urlConfig.getProfileImageBaseUrl()+image);
        return a;
    }

    public Double getAverageRating(String addon) {
        return store.getAverageRating(addon);
    }

    public int getUserRating(String urlIdentifier) {
        Optional<String> user = currentUser();
        if (urlIdentifier != null && !urlIdentifier.isEmpty() && user.isPresent()) {
            return store.getUserRating(urlIdentifier, user.get());
        }
        return -1;
    }

    public void setUserRating(String addon, int rating) {
        currentUser().ifPresent(user -> {
            store.setUserRating(addon, rating, user);
            evictCachedAddon(addon, user);
        });
    }

    /**
     * Drops the cached {@link #getAddon} results (key {@code 'addon' + url + '_' + user}) so the new
     * rating count and average show up immediately for the rater and for anonymous visitors. Other
     * users' entries expire with the 5 minute cache.
     */
    private void evictCachedAddon(String addon, String user) {
        Cache cache = cacheManager.getCache("cache5m");
        if (cache != null) {
            cache.evict("addon" + addon + "_" + user);
            cache.evict("addon" + addon + "_" + CurrentUser.ANONYMOUS);
        }
    }

    public void logAddonInstall(String addon, String version, String type) {
        store.logInstall(addon, version, type, currentUser().orElse(USER_NOT_LOGGED_IN));
    }

    @Transactional(readOnly = true)
    public @Nonnull List<@Nonnull String> getAddonInstalls(String addon) {
        Optional<String> user = currentUser();
        if (addon == null || user.isEmpty()) {
            return List.of();
        }
        return store.getAddonInstalls(addon, user.get());
    }

    @Transactional(readOnly = true)
    @Cacheable(value = "cache1h", key = "'installs' + #addon")
    public @Nonnull Integer getAddonInstallCount(String addon) {
        return Math.round((float)statsService.getAddonInstallCountExact(addon) /100)*100;
    }

    @Transactional(readOnly = true)
    public @Nonnull Integer getAddonInstallCountExact(String addon) throws EndpointForbiddenException {
        requireOwner(addon);
        return statsService.getAddonInstallCountExact(addon);
    }

    @Transactional(readOnly = true)
    public @Nonnull Long getAddonMavenDownloadCount(String addonUrl) throws EndpointForbiddenException {
        requireOwner(addonUrl);
        return statsService.getAddonMavenDownloadCount(addonUrl);
    }

    @Transactional(readOnly = true)
    public @Nonnull List<Long> getVisits(int days, String addonUrl) throws EndpointForbiddenException {
        requireOwner(addonUrl);
        return statsService.getVisits(days, addonUrl);
    }

    @Transactional(readOnly = true)
    public @Nonnull Map<String, Long> getCountries(int days, String addonUrl) throws EndpointForbiddenException {
        requireOwner(addonUrl);
        return statsService.getCountries(days, addonUrl);
    }

    @Override
    @Transactional(readOnly = true)
    public Addon getAddonInfo(String addonIdentifier) {
        return getAddon(addonIdentifier);
    }


    @Override
    public String getComponentUrl() {
        return urlConfig.getComponentUrl();
    }
}
