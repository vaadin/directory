import { makeAutoObservable } from 'mobx';

export class AppStore {
  applicationName = 'Vaadin Add-on Directory';
  homeTitle = 'Vaadin Directory – Add-ons, Plugins, Themes & Integrations';
  appDescription = 'Browse community-built Vaadin add-ons and plugins: extra UI components, themes and integrations for Java web apps. Filter by Vaadin version and rating.';
  appUrl = 'https://vaadin.com/directory/';
  appIcon = 'https://website.vaadin.com/hubfs/Logos/vaadin_symbol_RGB_500x500.png';
  // Empty means the front page: the document title is then homeTitle
  currentViewTitle = '';
  currentViewDescription = this.appDescription;
  searchViewScrollTop = 0;

  constructor() {
    makeAutoObservable(this);
  }

  setCurrentViewTitle(title: string) {
      this.currentViewTitle = title;
  }

}
export const appStore = new AppStore();
