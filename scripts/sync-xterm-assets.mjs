import { copyFileSync } from "node:fs";

for (const source of ["lib/xterm.js", "css/xterm.css", "LICENSE"]) {
  copyFileSync(
    new URL("../node_modules/@xterm/xterm/" + source, import.meta.url),
    new URL("../apps/android/app/src/main/assets/terminal/" + source.split("/").at(-1), import.meta.url),
  );
}
