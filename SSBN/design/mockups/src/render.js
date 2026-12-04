const { chromium } = require('playwright');
const path = require('path');
(async () => {
  const b = await chromium.launch();
  const [file, out, w, h, dsf] = process.argv.slice(2);
  const p = await b.newPage({ viewport: { width: +w, height: +h }, deviceScaleFactor: +(dsf || 2) });
  await p.goto('file://' + path.resolve(file));
  await p.evaluate(() => document.fonts.ready);
  await p.waitForTimeout(300);
  await p.screenshot({ path: out });
  await b.close();
})();
