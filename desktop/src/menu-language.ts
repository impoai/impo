import type { Menu, MenuItem } from 'electron';
import type { MessageId } from '../../web/src/i18n/catalog';
import { t } from './language';

const roleLabels: Partial<Record<string, MessageId>> = {
  editmenu: 'desktop.menu.edit',
  viewmenu: 'desktop.menu.view',
  windowmenu: 'desktop.menu.window',
  quit: 'desktop.main.quitImpo',
  undo: 'desktop.menu.undo',
  redo: 'desktop.menu.redo',
  cut: 'desktop.menu.cut',
  copy: 'desktop.menu.copy',
  paste: 'desktop.menu.paste',
  pasteandmatchstyle: 'desktop.menu.pasteAndMatchStyle',
  delete: 'desktop.menu.delete',
  selectall: 'desktop.menu.selectAll',
  startspeaking: 'desktop.menu.startSpeaking',
  stopspeaking: 'desktop.menu.stopSpeaking',
  reload: 'desktop.menu.reload',
  forcereload: 'desktop.menu.forceReload',
  toggledevtools: 'desktop.menu.toggleDevTools',
  resetzoom: 'desktop.menu.resetZoom',
  zoomin: 'desktop.menu.zoomIn',
  zoomout: 'desktop.menu.zoomOut',
  togglefullscreen: 'desktop.menu.toggleFullScreen',
  minimize: 'desktop.menu.minimize',
  zoom: 'desktop.menu.zoom',
  close: 'desktop.menu.close',
  front: 'desktop.menu.front',
  window: 'desktop.menu.windowList',
};

function localizeItem(item: MenuItem) {
  const role = item.role?.toLowerCase();
  const id = role && roleLabels[role];
  if (id) item.label = t(id);
  else if (role === 'about') item.label = t('desktop.menu.about', { product: t('app.name') });
  else if (item.submenu && item.label === 'Speech') item.label = t('desktop.menu.speech');
  item.submenu?.items.forEach(localizeItem);
}

export function localizedMenu(menu: Menu) {
  menu.items.forEach(localizeItem);
  return menu;
}
