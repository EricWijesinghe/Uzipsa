// The download block's scan code: the site's own address with ?download, where a phone goes on to its store.
// Wide screens only (download.css hides it on phones). Loaded by site.js and by the English home (SeoEnglish.java).
import { qrSvg } from './qr.js';

const box = document.getElementById('dl-qr');
if (box && matchMedia('(min-width: 900px)').matches) box.innerHTML = qrSvg(`${location.origin}/?download`);
