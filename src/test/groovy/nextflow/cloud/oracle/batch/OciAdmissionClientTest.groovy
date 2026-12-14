package nextflow.cloud.oracle.batch

import com.sun.net.httpserver.HttpServer
import groovy.json.JsonSlurper
import java.nio.file.Files
import spock.lang.Specification

class OciAdmissionClientTest extends Specification {
    def directory = Files.createTempDirectory('oci-admission-test')
    def credential = directory.resolve('token')
    HttpServer server

    def setup() {
        Files.writeString(credential,'test-credential-with-at-least-thirty-two-characters')
        Files.setPosixFilePermissions(credential, java.nio.file.attribute.PosixFilePermissions.fromString('rw-------'))
    }

    def cleanup() {
        server?.stop(0)
        Files.deleteIfExists(credential)
        Files.deleteIfExists(directory)
    }

    def 'loopback admission sends only opaque credentials and typed resource contract'() {
        given:
        def received=[]
        server=HttpServer.create(new InetSocketAddress('127.0.0.1',0),0)
        server.createContext('/admission/acquire') { exchange ->
            received.add([token:exchange.requestHeaders.getFirst('Authorization'),body:new JsonSlurper().parse(exchange.requestBody)])
            byte[] body='{"admitted":true}'.bytes
            exchange.sendResponseHeaders(200,body.length)
            exchange.responseBody.write(body)
            exchange.close()
        }
        server.start()
        def client=new OciAdmissionClient("http://127.0.0.1:${server.address.port}/admission",credential.toString())

        expect:
        client.acquire('attempt-1','amd64-2ocpu-16gb-100gb','ocid1.profile')
        received[0].body == [task_id:'attempt-1',resource_key:'amd64-2ocpu-16gb-100gb',profile_id:'ocid1.profile'] // gitleaks:allow -- synthetic reservation-token fixture, not a credential
        received[0].token.startsWith('Bearer ')
    }

    def 'contract rejection fails fast instead of leaving tasks waiting forever'() {
        given:
        server=HttpServer.create(new InetSocketAddress('127.0.0.1',0),0)
        server.createContext('/admission/acquire') { exchange ->
            exchange.sendResponseHeaders(400,-1)
            exchange.close()
        }
        server.start()
        def client=new OciAdmissionClient("http://127.0.0.1:${server.address.port}/admission",credential.toString())

        when:
        client.acquire('attempt','amd64-2ocpu-16gb-100gb','ocid1.profile')

        then:
        thrown(IllegalArgumentException)
    }

    def 'remote or credential-bearing endpoints and shared token files are rejected'() {
        when:
        new OciAdmissionClient('http://169.254.169.254/admission',credential.toString())
        then:
        thrown(IllegalArgumentException)

        when:
        Files.setPosixFilePermissions(credential,java.nio.file.attribute.PosixFilePermissions.fromString('rw-r--r--'))
        new OciAdmissionClient('http://127.0.0.1/admission',credential.toString())
        then:
        thrown(IllegalArgumentException)
    }
}
