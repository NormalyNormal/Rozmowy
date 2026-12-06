const fs = require('node:fs');
const path = require('node:path');
const { execFileSync } = require('node:child_process');

const root = __dirname;
const input = path.join(root, 'dist', 'win-unpacked');
const output = path.join(root, 'dist', 'Rozmowy-Windows-x64.zip');
if (!fs.existsSync(path.join(input, 'Rozmowy.exe'))) throw new Error('Nie znaleziono Rozmowy.exe w paczce Windows.');
fs.rmSync(output, { force: true });
if (process.platform === 'win32') {
  execFileSync('powershell.exe', ['-NoProfile', '-Command', 'Compress-Archive -Path "win-unpacked" -DestinationPath "Rozmowy-Windows-x64.zip" -Force'], { cwd: path.join(root, 'dist') });
} else {
  execFileSync('zip', ['-qr', output, 'win-unpacked'], { cwd: path.join(root, 'dist') });
}
console.log(`Gotowe: ${output}`);
