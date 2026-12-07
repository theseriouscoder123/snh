# Deck generator

Builds `docs/deck/PhoneNix_SNH-AD-04.pptx` (16 slides, explainer-video style, narration in the speaker notes).

1. `npm install pptxgenjs@4` somewhere and point `NODE_PATH` at its `node_modules`.
2. `PPTX_SKILL` must point at a folder containing `scripts/apply_theme.js` (writes the theme colours into the .pptx).
3. `node build.js` → `PhoneNix_SNH-AD-04.pptx` here (not committed).
4. `powershell -File render.ps1 -Deck <abs path to pptx> -OutDir render` → one PNG per slide, for checking layout.
5. `powershell -File final.ps1 -Deck <abs path to pptx> -OutDir ../../docs/deck` → fonts-embedded .pptx and a PDF.

Needs PowerPoint (steps 4–5) and the Manrope + Roboto Mono fonts installed. `img/` holds app screenshots
(emulator, env=sim) and the logo. Numbers on the slides come from `docs/spikes/RESULTS.md`; update them there first.
