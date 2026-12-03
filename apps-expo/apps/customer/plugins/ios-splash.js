// iOS launch screen in the Uzipsa brand without the expo-splash-screen package: the prebuild template's
// SplashScreen.storyboard already centres an image named "SplashScreen" at its own size; this adds that image (the
// blue wordmark at @3x, 200 pt wide) and paints the background white, as DODA's 2026-12-03 brand files ask.
// shortcut: edits the template storyboard text, upgrade to expo-splash-screen when the apps take a dependency change.
const fs = require('node:fs');
const path = require('node:path');
const { withDangerousMod } = require('expo/config-plugins');

const BACKGROUND = { r: 0xff, g: 0xff, b: 0xff }; // white in dark mode too: the wordmark is drawn for a white page
const LOGO = 'assets/splash-logo.png';
const BG_FROM = '<color key="backgroundColor" systemColor="systemBackgroundColor"/>';

const channel = (v) => (v / 255).toFixed(3);

module.exports = function withIosSplash(config) {
  return withDangerousMod(config, [
    'ios',
    (cfg) => {
      const { projectRoot, platformProjectRoot, projectName } = cfg.modRequest;
      const app = path.join(platformProjectRoot, projectName);
      const set = path.join(app, 'Images.xcassets', 'SplashScreen.imageset');
      fs.mkdirSync(set, { recursive: true });
      fs.copyFileSync(path.join(projectRoot, LOGO), path.join(set, 'splash-logo@3x.png'));
      const contents = {
        images: [{ idiom: 'universal', filename: 'splash-logo@3x.png', scale: '3x' }],
        info: { version: 1, author: 'expo' },
      };
      fs.writeFileSync(path.join(set, 'Contents.json'), JSON.stringify(contents, null, 2));

      const storyboard = path.join(app, 'SplashScreen.storyboard');
      const xml = fs.readFileSync(storyboard, 'utf8');
      if (!xml.includes(BG_FROM)) throw new Error('SplashScreen.storyboard changed: update plugins/ios-splash.js');
      const { r, g, b } = BACKGROUND;
      const bg = `<color key="backgroundColor" red="${channel(r)}" green="${channel(g)}" blue="${channel(b)}" alpha="1" colorSpace="custom" customColorSpace="sRGB"/>`;
      fs.writeFileSync(storyboard, xml.replace(BG_FROM, bg));
      return cfg;
    },
  ]);
};
