package nextflow.cloud.oracle.batch

import groovy.json.JsonOutput
import groovy.json.JsonSlurper
import groovy.transform.CompileStatic
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermission
import java.time.Duration

/** Optional same-controller coordinator. A budget is NOT an OCI reservation. */
@CompileStatic
class OciAdmissionClient {
    private final String endpoint
    private final Path tokenFile
    private volatile long unavailableUntil
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).followRedirects(HttpClient.Redirect.NEVER).build()

    OciAdmissionClient(String endpoint, String tokenFile) {
        final uri = URI.create(endpoint)
        if( uri.scheme != 'http' || !(uri.host in ['127.0.0.1','localhost','::1']) || uri.userInfo || uri.query || uri.fragment )
            throw new IllegalArgumentException('Admission must use a loopback HTTP coordinator URL without credentials/query/fragment')
        this.endpoint = endpoint.replaceAll('/+$','')
        this.tokenFile = Path.of(tokenFile)
        if( !this.tokenFile.isAbsolute() || !Files.isRegularFile(this.tokenFile) || Files.size(this.tokenFile) > 512 )
            throw new IllegalArgumentException('Admission token file must be a private absolute regular file')
        final permissions = Files.getPosixFilePermissions(this.tokenFile)
        if( permissions.any { it.name().startsWith('GROUP_') || it.name().startsWith('OTHERS_') } )
            throw new IllegalArgumentException('Admission token file must not be accessible by group or others')
    }

    protected Map call(String operation, Map payload) {
        final token = Files.readString(tokenFile).trim()
        if( token.length() < 32 || token.length() > 256 ) throw new IllegalArgumentException('Invalid admission credential')
        final request = HttpRequest.newBuilder(URI.create("$endpoint/$operation"))
            .timeout(Duration.ofSeconds(5)).header('Authorization', "Bearer $token")
            .header('Content-Type','application/json')
            .POST(HttpRequest.BodyPublishers.ofString(JsonOutput.toJson(payload))).build()
        final response = http.send(request, HttpResponse.BodyHandlers.ofString())
        if( response.statusCode() >= 400 && response.statusCode() < 500 )
            throw new IllegalArgumentException("Admission contract rejected $operation (HTTP ${response.statusCode()}); reconcile the run contract before retrying")
        if( response.statusCode() != 200 )
            throw new IOException("Admission coordinator rejected $operation (HTTP ${response.statusCode()}); no OCI submission is authorized")
        return (Map)new JsonSlurper().parseText(response.body())
    }

    boolean acquire(String taskId, String resourceKey, String profileId) {
        if( System.currentTimeMillis() < unavailableUntil ) return false
        try {
            return call('acquire', [task_id:taskId, resource_key:resourceKey, profile_id:profileId]).get('admitted') == Boolean.TRUE
        }
        catch( IOException e ) {
            unavailableUntil = System.currentTimeMillis()+5000
            throw e
        }
    }

    void event(String taskId, String event, String jobId = null) {
        call('event', [task_id:taskId, event:event, job_id:jobId])
    }
}
