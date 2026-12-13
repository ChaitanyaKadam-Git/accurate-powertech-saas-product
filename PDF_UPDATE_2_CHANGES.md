# Update 2 – contents page prices hidden, technical diagram optional

| File | Change |
|---|---|
| backend/.../QuotationPdfRenderer.java | `toc()`: removed the "GST rate" and "Total incl. GST" tiles. Removed the auto-drawn schematic. `textSection()`: a "System Description" section prints its image(s) as the technical diagram after the first paragraph; no image = no diagram. |
| backend/.../TemplateService.java | New quotations no longer copy the company diagram into the System Description section. |
| frontend/src/app/quote-form.component.ts | Section editor: Add technical diagram / Replace / Remove, and "Use saved company diagram". |
| frontend/src/app/sections.component.ts | Settings label/text: the saved diagram is only offered in the editor, never added automatically. |

No change to GST maths, totals, database or the Commercial Offer page.
