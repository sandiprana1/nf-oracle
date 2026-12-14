/* Copyright 2013-2026, Seqera Labs
 * Licensed under the Apache License, Version 2.0. */
package nextflow.cloud.oracle.batch

import groovy.json.JsonOutput
import groovy.json.JsonSlurper
import groovy.transform.CompileStatic
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.nio.file.NoSuchFileException

/** Durable per-work-directory identity. Requires a single writer per Nextflow session. */
@CompileStatic
class OciSubmissionJournal {
    private final Path path
    private final String runId
    private final String taskHash
    private Map<String,Object> record = new LinkedHashMap<>()

    OciSubmissionJournal(Path path, String runId, String taskHash) {
        this.path=path;this.runId=runId;this.taskHash=taskHash
        try {
            if( Files.size(path)>65536 ) throw new IllegalArgumentException('Submission journal exceeds 64 KiB')
            final value=new JsonSlurper().parseText(Files.readString(path))
            if( !(value instanceof Map) || ((Map)value).get('schema_version') != 1 || ((Map)value).get('run_id') != runId || ((Map)value).get('task_hash') != taskHash )
                throw new IllegalArgumentException('Submission journal identity/schema mismatch; preserve evidence and reconcile before retrying')
            if( !(((Map)value).get('attempt_id')?.toString() ==~ /[A-Za-z0-9][A-Za-z0-9._-]{0,99}/) ||
                !(((Map)value).get('retry_token')?.toString() ==~ /[A-Za-z0-9][A-Za-z0-9._-]{0,255}/) ||
                !(((Map)value).get('state') in ['SUBMITTING','SUBMITTED','TERMINAL','UNCERTAIN','CANCEL_REQUESTED','CANCELLATION_UNCONFIRMED','PREPARED']) )
                throw new IllegalArgumentException('Invalid submission journal attempt/token/state; preserve evidence and reconcile')
            record.putAll((Map<String,Object>)value)
        }
        catch( NoSuchFileException ignored ) { /* Only an authoritative not-found starts a new journal. */ }
    }

    synchronized Map<String,Object> snapshot() { new LinkedHashMap<String,Object>(record) }

    synchronized void save(String state, String attemptId, String token, String jobId=null) {
        final next=new LinkedHashMap<String,Object>(record)
        if( next.get('attempt_id') != attemptId ) next.remove('job_id')
        next.putAll([schema_version:1,run_id:runId,task_hash:taskHash,state:state,
                     attempt_id:attemptId,retry_token:token,updated_at:java.time.Instant.now().toString()])
        if( jobId ) next.put('job_id',jobId)
        if( state == 'PREPARED' ) next.remove('job_id')
        Files.writeString(path,JsonOutput.toJson(next),StandardOpenOption.CREATE,StandardOpenOption.TRUNCATE_EXISTING)
        record=next
    }
}
