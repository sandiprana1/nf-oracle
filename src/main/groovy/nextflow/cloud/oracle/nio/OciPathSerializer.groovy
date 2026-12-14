/*
 * Copyright 2013-2026, Seqera Labs
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package nextflow.cloud.oracle.nio

import com.esotericsoftware.kryo.Kryo
import com.esotericsoftware.kryo.Serializer
import com.esotericsoftware.kryo.io.Input
import com.esotericsoftware.kryo.io.Output
import groovy.transform.CompileStatic
import nextflow.util.SerializerRegistrant
import org.pf4j.Extension

@Extension
@CompileStatic
class OciPathSerializer extends Serializer<OciPath> implements SerializerRegistrant {

    @Override
    void register(Map<Class,Object> serializers) {
        serializers.put(OciPath, OciPathSerializer)
    }

    @Override
    void write(Kryo kryo, Output output, OciPath target) {
        output.writeString(target.toUri().toString())
    }

    @Override
    OciPath read(Kryo kryo, Input input, Class<OciPath> type) {
        OciPathFactory.create(input.readString())
    }
}
