/*
 * Copyright 2013-2026, Seqera Labs
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package nextflow.cloud.oracle.batch

import nextflow.cloud.oracle.config.OciImagePreparationMode

interface OciImagePreparer {
    String prepare(String sourceImage, OciImagePreparationMode mode)
}
