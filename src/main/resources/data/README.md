# Toll plaza catalog

## Base catalog

`pracas-de-pedagio.csv` is a bundled snapshot of the public Sem Parar toll plaza catalog, version 0.2.1, collected on 2026-11-25. The dataset is distributed under CC BY 4.0.

- Catalog and license: https://github.com/Sem-Parar/SEM-PARAR-PEDAGIOS
- CSV source: https://github.com/Sem-Parar/SEM-PARAR-PEDAGIOS/blob/main/dados/pracas-de-pedagio.csv
- Methodology: https://github.com/Sem-Parar/SEM-PARAR-PEDAGIOS/blob/main/docs/metodologia-e-fontes.md
- The row's `fonte` URL is persisted as `source_url`; source and plaza id are persisted as `source` and `external_source_id`.

The snapshot has 318 conventional toll plazas: 162 federal and 156 state plazas in SP. The importer retains 286 as geolocated and keeps 32 as `PENDENTE` because their coordinates are too coarsely rounded. Pending points are never returned to the map.

## Supplementary official catalogs

`pracas-estaduais-complementares.csv` adds public state-concession records with a verified source URL on each row. The current EGR list identifies 10 active plazas in RS; their names, roads and current kilometer marks were cross-checked against the current EGR pages. Exact coordinates come from the RS transport planning study, which publishes DMS coordinates. For the seven conventional EPR Sul de Minas plazas, coordinates come from ARTEMIG concession documents, while the current concession operator's operations page confirms the plazas and kilometer marks. The ARTEMIG Vias do Café contract document has six active plaza locations but contains conflicting coordinate representations; these six are retained with `PENDENTE` geolocation and are excluded from map results until reconciled.

- EGR current plazas: https://www.egr.rs.gov.br/pracas-de-pedagio
- EGR current road segments and km: https://www.egr.rs.gov.br/confira-aqui-os-trechos-das-rodovias-administradas-pela-egr
- RS official coordinate study (2017): https://transportes.rs.gov.br/upload/arquivos/201803/06173256-produto-p10-modelagem.pdf
- ARTEMIG / EPR Sul de Minas coordinates: https://artemig.mg.gov.br/wp-content/uploads/2025/10/01_Termo_Aditivo_Lote-2.pdf and https://artemig.mg.gov.br/wp-content/uploads/2025/10/PER_Lote-2.pdf
- Current EPR Sul de Minas operations and km: https://eprsuldeminas.com.br/operacoes/
- ARTEMIG Vias do Café locations: https://artemig.mg.gov.br/wp-content/uploads/2025/10/PER_Lote-3.pdf
- Current Vias do Café tolls: https://eprviasdocafe.com.br/tarifa-de-pedagio/

The RS coordinate report is older than the current operating list. Current EGR names and kilometer marks are used, with the official coordinate study used only for the precise point. The report and current list disagree on the Boa Vista do Sul kilometer and the report uses an older road label for Coxilha. Coordinates are not shifted to resolve these metadata differences. ARTEMIG's Vias do Café document has discrepancies between DMS and UTM coordinates; no point from that set is displayed.

## Coverage and import

Together these snapshots contain 341 rows: 162 federal and 179 state. Of these, 303 are geolocated and eligible to be returned when a route intersects them; 38 remain pending. Current state coverage in these snapshots is SP (173), MG (50, including six pending), RS (17), PR (31), GO (15), RJ (14), SC (11), MT (11), MS (9), ES (7), TO (2), and PA (1). These figures count catalog rows, not all plazas in those states. The catalogs do not establish complete coverage for Brazil; municipal plazas, free-flow portals, and other state or private sources remain incomplete or absent.

Both CSV files are bundled and imported at backend startup with an idempotent upsert keyed by source and external plaza id. Re-running the import updates existing rows rather than duplicating them. New revisions require updating the checked-in snapshot and its collection date. Per-source logs report read, insert, update, ignored, and pending counts.
