// @capacitor/browser binds the Custom Tabs service on every onResume and, once it
// connects, calls CustomTabsClient.warmup() on the MAIN thread. warmup() is a
// synchronous Binder call into Chrome; when Chrome is cold or busy it blocks the
// UI thread long enough for an input-dispatch ANR (Play vitals, Nov 2026:
// "Browser$1.onCustomTabsServiceConnected", Slow Binder call). warmup is only a
// hint, so run it on a short-lived background thread and ignore its failures.
// Drop this patch once the plugin stops calling warmup on the main thread.
import { readFileSync, writeFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';

const root = new URL('../node_modules/@capacitor/browser/', import.meta.url);
const version = JSON.parse(readFileSync(new URL('package.json', root), 'utf8')).version;
if (version !== '8.0.4') throw new Error(`Review the Custom Tabs warmup patch for @capacitor/browser ${version}`);

const file = fileURLToPath(new URL('android/src/main/java/com/capacitorjs/plugins/browser/Browser.java', root));
const before = `            customTabsClient = client;
            client.warmup(0);`;
const after = `            customTabsClient = client;
            // WorldOS patch: warmup() is a blocking Binder call; keep it off the UI thread.
            Thread warmup = new Thread(() -> {
                try {
                    client.warmup(0);
                } catch (RuntimeException ignored) {}
            }, "CustomTabsWarmup");
            warmup.setDaemon(true);
            warmup.start();`;

const source = readFileSync(file, 'utf8');
if (!source.includes(after)) {
  if (source.split(before).length !== 2) throw new Error('Unexpected @capacitor/browser Browser.java');
  writeFileSync(file, source.replace(before, after));
}
console.log('Browser: Custom Tabs warmup runs off the main thread');
