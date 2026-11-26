package com.nexoxyz;

import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

@Component
public class TollCatalogBootstrap implements ApplicationRunner {
    private final TollLocationService tolls;
    private final SupplementalTollCatalogImporter supplemental;

    public TollCatalogBootstrap(TollLocationService tolls, SupplementalTollCatalogImporter supplemental) {
        this.tolls = tolls; this.supplemental = supplemental;
    }

    @Override
    public void run(ApplicationArguments args) {
        tolls.importBundledCatalog();
        supplemental.importCatalog();
    }
}
