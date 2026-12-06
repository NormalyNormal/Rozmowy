const { app, BrowserWindow, Menu, shell, session } = require('electron');

const APP_URL = 'https://rozmowy-android.web.app/';
const APP_HOST = new URL(APP_URL).host;

function createWindow() {
  const window = new BrowserWindow({
    width: 1280,
    height: 860,
    minWidth: 820,
    minHeight: 600,
    title: 'Rozmowy',
    backgroundColor: '#10130f',
    ...(process.platform === 'darwin' ? { titleBarStyle: 'hiddenInset' } : {}),
    webPreferences: {
      contextIsolation: true,
      nodeIntegration: false,
      sandbox: true,
      webSecurity: true
    }
  });

  window.webContents.setWindowOpenHandler(({ url }) => {
    if (url.startsWith('https://') || url.startsWith('mailto:')) shell.openExternal(url);
    return { action: 'deny' };
  });
  window.webContents.on('will-navigate', (event, url) => {
    const destination = new URL(url);
    if (destination.host !== APP_HOST) {
      event.preventDefault();
      if (destination.protocol === 'https:' || destination.protocol === 'mailto:') shell.openExternal(url);
    }
  });
  window.loadURL(APP_URL);
  return window;
}

const menuTemplate = [
  ...(process.platform === 'darwin' ? [{ role: 'appMenu' }] : []),
  { label: 'Plik', submenu: [{ role: 'reload', label: 'Odśwież' }, { type: 'separator' }, { role: 'quit', label: 'Zamknij Rozmowy' }] },
  { label: 'Edycja', submenu: [{ role: 'undo', label: 'Cofnij' }, { role: 'redo', label: 'Ponów' }, { type: 'separator' }, { role: 'cut', label: 'Wytnij' }, { role: 'copy', label: 'Kopiuj' }, { role: 'paste', label: 'Wklej' }, { role: 'selectAll', label: 'Zaznacz wszystko' }] },
  { label: 'Widok', submenu: [{ role: 'resetZoom', label: 'Rozmiar domyślny' }, { role: 'zoomIn', label: 'Powiększ' }, { role: 'zoomOut', label: 'Pomniejsz' }, { type: 'separator' }, { role: 'togglefullscreen', label: 'Pełny ekran' }] },
  { label: 'Pomoc', submenu: [{ label: 'Otwórz wersję webową', click: () => shell.openExternal(APP_URL) }] }
];

app.whenReady().then(() => {
  Menu.setApplicationMenu(Menu.buildFromTemplate(menuTemplate));
  session.defaultSession.setPermissionRequestHandler((_contents, _permission, callback) => callback(false));
  createWindow();
  app.on('activate', () => { if (BrowserWindow.getAllWindows().length === 0) createWindow(); });
});

app.on('window-all-closed', () => { if (process.platform !== 'darwin') app.quit(); });
