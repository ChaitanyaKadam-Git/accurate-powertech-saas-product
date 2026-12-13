# Quotation PDF redesign – what changed

New design for **quotation** PDFs (cover photo, contents, cover letter, lettered chapters, thank-you page).
Proforma and tax invoices are untouched and still use the GST invoice layout in `PdfService`.

| File | Change |
|---|---|
| `backend/src/main/java/com/saas/quote/QuotationPdfRenderer.java` | NEW. Draws the whole quotation PDF. |
| `backend/src/main/java/com/saas/quote/PdfKit.java` | NEW. Brand colours, embedded fonts, table/tile helpers. |
| `backend/src/main/java/com/saas/quote/PdfService.java` | `build()` sends quotations to the new renderer; old quotation-only drawing code removed. Invoice code unchanged. |
| `backend/src/main/resources/fonts/*.ttf` | NEW. Montserrat ExtraBold, Poppins (Regular/Medium/Bold), Carlito (Lato-based). All SIL OFL. |
| `backend/src/main/resources/pdf/cover-default.jpg`, `end-default.jpg` | NEW. Fallback photos when no cover image is uploaded. |
| `backend/src/main/resources/application.yml` | NEW `app.pdf.*` settings (tagline, closing line, thank-you page, generation chapter assumptions). |
| `backend/pom.xml` | Added `spring-boot-starter-test` (test scope) for the smoke test. |
| `backend/src/test/java/com/saas/quote/QuotationPdfRendererTest.java` | NEW. Writes sample PDFs to `backend/target/`. |

No database or frontend change.
