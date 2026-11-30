import './addon-view.css';
import '../../components/addon-icon';
import { RatingStars, RatingEvent } from '../../components/rating-stars';
import './install-tabsheet';
import './highlight-carousel';
import './feature-matrix';
import './contributors';
import Addon from 'Frontend/generated/org/vaadin/directory/endpoint/addon/Addon';
import Link from 'Frontend/generated/org/vaadin/directory/endpoint/addon/Link';
import AddonVersion from 'Frontend/generated/org/vaadin/directory/endpoint/addon/AddonVersion';
import { getAddon, getUserRating, setUserRating, getAddonInstallCount } from 'Frontend/generated/AddonEndpoint';
import '@vaadin/select';
import '@vaadin/item';
import '@vaadin/list-box';
import { html, nothing, render } from 'lit';
import { customElement, state } from 'lit/decorators.js';
import { View, AddonJsonLd } from '../view';
import { BeforeEnterObserver, RouterLocation } from '@vaadin/router';
import { unsafeHTML } from 'lit/directives/unsafe-html.js';
import { guard } from 'lit/directives/guard.js';
import DomPurify from 'dompurify';
import { Marked, type RendererObject } from 'marked';
import { markedHighlight } from 'marked-highlight';
import { highlight, languages, util } from 'prismjs';
// Prism theme: antlers' prism.css, loaded from the CDN in global.css.
// markup (html/xml), css, clike and javascript are already in the prismjs core.
import 'prismjs/components/prism-java';
import 'prismjs/components/prism-typescript';
import 'prismjs/components/prism-kotlin';
import 'prismjs/components/prism-groovy';
import 'prismjs/components/prism-bash';
import 'prismjs/components/prism-json';
import 'prismjs/components/prism-yaml';
import 'prismjs/components/prism-properties';
import 'prismjs/components/prism-sql';
import '@vaadin/avatar/src/vaadin-avatar';
import { appStore } from 'Frontend/stores/app-store';
import { searchStore } from 'Frontend/views/search/search-store';
import { router } from '../../index';

import { SearchEndpoint } from 'Frontend/generated/endpoints';
import './discourse-comments'

@customElement('addon-view')
export class AddonView extends View implements BeforeEnterObserver {

  @state()
  private addon?: Addon;

  @state()
  private version?: AddonVersion;

  @state()
  private installCount: number = 0;

  // A per-instance Marked. The old `marked.setOptions({ highlight })` did
  // nothing: the `highlight` option was removed in marked v8, so code blocks
  // were never highlighted. marked-highlight is the replacement.
  private md: Marked;

  constructor() {
    super();
    this.md = new Marked(
      markedHighlight({
        langPrefix: 'language-',
        highlight: (code, lang) => {
          const grammar = languages[lang];
          // Unknown languages must still be HTML-escaped. Otherwise an XML
          // sample labelled as an unsupported language is parsed as HTML and
          // stripped by DomPurify.
          return grammar ? highlight(code, grammar, lang) : (util.encode(code) as string);
        },
      }),
      {
        renderer: this.createRenderer(),
      }
    );
  }

  private markdown(source?: string): string {
    return DomPurify.sanitize(this.md.parse(source || '', { async: false }) as string);
  }

  createRenderer(): RendererObject {
    const thisView = this;

    return {
        link({ tokens, href }) {
        // Ensure href is a string
        href = href || '';

        // Check if the href is a relative URL
        const isRelative = !/^(?:[a-z]+:)?\/\//i.test(href) && !href.startsWith('#') && !href.startsWith('mailto:');

        if (isRelative) {
            // Remove trailing slash from BASEURL and leading slash from href to avoid double slashes
            const base = thisView.getGitHubLink();
            const path = href.replace(/^\//, '');
            href = `${base}/${path}`;
        }

        const text = this.parser.parseInline(tokens);
        return `<a href="${href}">${text}</a>`;
        },
    };
  }

  render() {
    if (!this.addon || !this.version) {
      return html`<section class="main"><h3>Hmm... That add-on was not found.</h3>
      <div>${appStore.appUrl? html`<a href="${appStore.appUrl}">Try search for it instead.</a>`:''}</div></section>`;
    }

    const params = new URLSearchParams();
    params.set('q', searchStore.query);

    return html`
      <a href="${router.baseUrl}?${params}" class="back-to-search">← Back</a>
      <section class="main">

        ${this.addon.canEdit
          ? html`<a class="edit-button" href="${this.addon.editUrl}" target="_blank" router-ignore noopener>Edit</a>
                 <a class="edit-button stats-button" href="${router.urlForPath('component/:addon/stats', {addon: this.addon.urlIdentifier})}">Stats</a>`
          : nothing}
        <addon-icon src="${this.addon.icon}"></addon-icon>
        <h2 class="addon-name">${this.addon.name}</h2>
        <p class="addon-summary">${this.addon.summary}</p>

        <section class="meta">
          <section class="author">
            <h3>Author</h3>
            <button @click="${this.searchByAuthor}">
              <vaadin-avatar .img="${this.addon.authorImage}" name="${this.addon.author}"></vaadin-avatar>
              ${this.addon.author}
            </button>
          </section>

          ${this.getGitHubLink() ? html`
            <section class="contributors">
              <github-contributors repositoryUrl="${this.getGitHubLink()}"></github-contributors>
            </section>
          `:nothing}

          <section class="rating">
            <h3>Rating</h3>
            <rating-stars
              id="rating-stars"
              @rating=${this.addRating}
              @login-request=${this.requestLogin}
              ?loginrequired="${!this.isAuthenticated()}"
              userrating="0"
              avgrating="${this.addon.rating}"
              ratingcount="${this.addon.ratingCount}">
            </rating-stars>
          </section>

          ${this.addon.links.length > 0 ? html`
            <section class="links">
              <h3>Links</h3>
              ${this.getHighlightLinks()}
            </section>
          `:nothing}
          <section class="popularity" title="User installs during last 6 months">
              <h3>Popularity</h3>
              ${this.installCount < 100? "<100": this.installCount+"+"}
          </section>
        </section>

        <highlight-carousel class="highlights" .addon=${this.addon}></highlight-carousel>

        ${unsafeHTML(
          this.markdown(this.addon.description)
        )}

        ${this.addon.codeSamples && this.addon.codeSamples.length > 0 ?
          html`<h2>Sample code</h2>
            ${this.addon.codeSamples.map((s) => html`
              <pre class="sample-code ${s?.type}">${s?.code}</pre>
            `)}`
          :
          html``
        }
        
        <section class="footer">
          ${this.addon.tags.map((tag) => html`
            <button class="tag" @click=${() => this.searchByTag(tag)}>${tag}</button>
          `)}
          <p class="updated">Last updated: ${this.addon.lastUpdated}</p>
        </section>

        <section id="discussion" class="discussion">
          <discourse-comments
             discourseUrl="${this.getForumUrl()}"
              addon="${this.getForumId(this.addon)}"
              discourseEmbedUrl="${this.getUrlToThisAddon()}">
          </discourse-comments>
        </section>

      </section>

      <section class="sidebar">
        <section class="versions">
          <header>
            <h3>Version</h3>
            <vaadin-select
              theme="version-select"
              value="${this.version?.name}"
              @value-changed=${this.versionChange}
              .renderer="${guard(
                [],
                () => (elem: HTMLElement) =>
                  render(
                    html`
                      <vaadin-list-box>
                        ${this.addon?.versions.sort(this.versionOrder).map((v) => html`
                          <vaadin-item value="${v.name}" label="${v.name}">
                            <span>${v.name}</span>
                            <span class="maturity ${v.maturity.toLowerCase()}">${v.maturity.toLowerCase()}</span>
                            <span class="release-date">${v.date}</span>
                          </vaadin-item>
                        `)}
                      </vaadin-list-box>
                    `,
                    elem
                  )
              )}">
            </vaadin-select>
            <install-tabsheet .addon="${this.addon}" .version="${this.version}"></install-tabsheet>
          </header>
  
          <section class="release-notes">
            ${unsafeHTML(
              this.markdown(this.version.releaseNotes)
            )}
          </section>
  
          <dl class="details">
            <dt>Released</dt><dd>${this.version?.date}</dd>
            <dt>Maturity</dt><dd>${this.version?.maturity}</dd>
            <dt>License</dt><dd>${this.version?.license}</dd>
          </dl>
  
          <h4>Compatibility</h4>
          <dl class="compatibility">
            <dt>Framework</dt>
            ${this.version?.compatibility.map((compat) => html`
                <dd>${compat}</dd>
            `)}
            ${this.getAlsoSupported(this.addon, this.version)}
  
            <dt>Browser</dt>
            ${this.version?.browserCompatibility.length > 0 ? this.version?.browserCompatibility.map(
              (compat) => html`<dd>${compat}</dd>`
            ) : html`<dd>N/A</dd>` }
          </dl>
        </section>
        <section class="versions">
          <h4>Version Matrix</h4>
          <feature-matrix .addon="${this.addon.urlIdentifier}" class="compatibility-matrix"></feature-matrix>
          <h4  id="links">Links</h4>
          <ul>
            ${this.addon.links.map((l: Link) => html`
              <li><a href="${l.href}" router-ignore>${l.name}</a></li>
            `)}
          </ul>
        </section>
      </section>
    `;
  }

  getForumId(addon : Addon) {
    // Return lowercase name with blanks replaced with -
    return addon.name.toLowerCase().replace(/ /g, '-').replace(/[^a-z0-9-]/g, '');
  }

  getUrlToThisAddon() {
    var canonicalUrl = this.addon ? router.urlForPath('component/:addon', {addon: this.addon!.urlIdentifier}) :'';
        canonicalUrl = canonicalUrl.startsWith("/directory/")? canonicalUrl.substring(11) : canonicalUrl;
        canonicalUrl = (canonicalUrl.startsWith("/") && appStore.appUrl.endsWith("/"))?
              appStore.appUrl + canonicalUrl.substring(1) :
              appStore.appUrl + canonicalUrl;
    return canonicalUrl;
  }

  getForumUrl() {
    let link = window.location.hostname == 'vaadin.com'
      ? 'https://vaadin.com/forum/'
      : 'https://preview.vaadin.com/forum/';
    return link;
  }

  versionOrder(a: AddonVersion, b: AddonVersion): number {
    return a.date < b.date ? 1:-1;
  }

  getLatestVersion(): AddonVersion | undefined {
    return this.addon?.versions.sort(this.versionOrder)[0];
  }

  getAlsoSupported(addon: Addon, currentVersion: AddonVersion) {
    // Collect supported data
    const supportedByOthers = new Map<string, string>();
    addon.versions.reverse().forEach(v => // reverse to keep the latest one
      v.compatibility.forEach((c:string) => supportedByOthers.set(c, v.name))
    );
    // Delete versions supported byt this
    currentVersion.compatibility
      .forEach(c => supportedByOthers.delete(c));

    const versions = Array.from(supportedByOthers.keys());
    if (versions.length > 0) {
      return versions.reverse().map((c) => html`
        <dd>${c} in <a href="${router.urlForPath('component/:addon/:version?', {addon: addon.urlIdentifier, version: supportedByOthers.get(c)+'' })}">${supportedByOthers.get(c)}</a></dd>
      `);
    } else {
      return nothing;
    }
  }

  getGitHubLink() {
    const link = this.addon?.links.find((link) =>
      link.href.match(/http(s)?:\/\/github.com\/[-_\w\d]+\/[-_\w\d]+(.git)?/)
    );
    return link ? link.href : null;
  }

  getHighlightLinks() {
    const gitHubLink = this.getGitHubLink();
    const demoLink = this.addon?.links.find((link) => link.name.match(/demo/i));
    const kofiLink = this.addon?.links.find((link) =>
      link.href.match(/http(s)?:\/\/ko-fi.com\/[-_\w\d]+/)
    );

    return html` <ul>
      ${demoLink
        ? html` <li>
            <a href="${demoLink.href}" target="_blank" router-ignore noopener>Demo</a>
          </li>`
        : nothing}
      ${gitHubLink
        ? html` <li>
            <a href="${gitHubLink}" target="_blank" router-ignore noopener>GitHub</a>
          </li>`
        : nothing}
      ${kofiLink
        ? html` <li>
            <a href="${kofiLink.href}" target="_blank" router-ignore noopener>Tip me</a>
          </li>`
        : nothing}
    </ul>`;
  }

  async onBeforeEnter(location: RouterLocation) {
    const urlIdentifier = location.params.addon as string;
    const urlVersion = location.params.version as string;
    this.addon = await getAddon(urlIdentifier);
    if (this.addon) {
      if (urlVersion) {
        const found = this.addon?.versions.find(
          (v: AddonVersion) => v.name == urlVersion
        );
        this.version = found ? found : this.getLatestVersion();
      } else {
        this.version = this.getLatestVersion();
      }
      appStore.currentViewTitle = this.addon.name;
      this.updatePageMetadata();
    }
  }

  firstUpdated() {
    if (this.addon) {
      getAddonInstallCount(this.addon.urlIdentifier, {mute: true}).then(v =>  {this.installCount = v;});
      this.updateUserRating();
    }
  }

  searchByAuthor() {
    if (this.addon) {
      this.searchByUser(this.addon.author);
    }
  }

  searchByTag(tag: string) {
    window.location.href = router.baseUrl + '?q=tag:' + tag;
  }

  searchByVersion(v: string) {
    window.location.href = router.baseUrl + '?q=v:' + v;
  }

  searchByUser(user: string) {
    if (user) {
      window.location.href = router.baseUrl + '?q=author:' + user.replace(/ /g,'_');
    } else {
      window.location.href = router.baseUrl;
    }

  }

  // Refresh the rating stars when HaaS reports the (async) login state, e.g. on a direct page load
  // (haas-loader fires haas-profile-updated after user-info loads). install-tabsheet listens too.
  private onHaasUserInfoChanged = () => this.updateUserRating();

  connectedCallback(): void {
    super.connectedCallback();
    window.addEventListener('haas-profile-updated', this.onHaasUserInfoChanged);
  }

  disconnectedCallback(): void {
    window.removeEventListener('haas-profile-updated', this.onHaasUserInfoChanged);
    super.disconnectedCallback();
  }

  requestLogin() {
    window.haas.login();
  }

  async addRating(e: RatingEvent) {
    const stars = e.target as RatingStars;
    stars.userrating = e.rating;
    const urlIdentifier = this.addon?.urlIdentifier;
    await setUserRating(urlIdentifier, e.rating);
    // Refresh the average and count so the new rating is reflected right away
    const updated = await getAddon(urlIdentifier);
    if (updated) {
      stars.avgrating = updated.rating;
      stars.ratingcount = updated.ratingCount;
    }
  }

  async updateUserRating() {
    const stars = this.renderRoot.querySelector('#rating-stars') as RatingStars;
    if (!stars) return;

    stars.userrating = 0;
    stars.loginrequired = !this.isAuthenticated();
    if (stars.loginrequired) return;

    getUserRating(this.addon?.urlIdentifier, {mute:true})
      .then((v: number) =>  {
        stars.userrating = v;
      });
  }

  updatePageMetadata(): void {

    // Construct canonical URL
    var canonicalUrl = this.getUrlToThisAddon();

    // Create search metadata
    const addonMetadata = new AddonJsonLd(
      this.addon!.name,
      canonicalUrl,
      this.addon!.author,
      this.addon!.icon,
      null, // TODO: Support screenshots
      this.addon!.lastUpdated,
      this.addon!.rating,
      this.addon!.ratingCount
    );
    addonMetadata.appendOrReplaceToHead();

    // Update Canonical URL
    const canonical = document.head.querySelector('link[rel="canonical"]') as HTMLElement; 
    if (canonical) canonical.setAttribute("href",canonicalUrl);

    // Update Twitter metadata
    const title = document.head.querySelector('meta[name="twitter:title"]') as HTMLElement; 
    const summary = document.head.querySelector('meta[name="twitter:description"]') as HTMLElement; 
    const icon = document.head.querySelector('meta[name="twitter:image"]') as HTMLElement; 
    if (title) title.setAttribute("content",this.addon!.name);
    if (summary) summary.setAttribute("content",this.addon!.summary);
    if (icon) icon.setAttribute("content",this.addon!.icon ? this.addon!.icon : "https://vaadin.com/images/directory/addon-icon-default.png");
  }


  versionChange(e: CustomEvent) {
    if (e && e.detail && e.detail && e.detail.value) {
      const found = this.addon?.versions.find(
        (v: AddonVersion) => v.name == e.detail.value
      );
      this.version = found ? found : this.getLatestVersion();
    } else {
      this.version = this.getLatestVersion();
    }
  }

}

