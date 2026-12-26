/*
 *  Licensed to the Apache Software Foundation (ASF) under one
 *  or more contributor license agreements.  See the NOTICE file
 *  distributed with this work for additional information
 *  regarding copyright ownership.  The ASF licenses this file
 *  to you under the Apache License, Version 2.0 (the
 *  "License"); you may not use this file except in compliance
 *  with the License.  You may obtain a copy of the License at
 *
 *    http://www.apache.org/licenses/LICENSE-2.0
 *
 *  Unless required by applicable law or agreed to in writing,
 *  software distributed under the License is distributed on an
 *  "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY
 *  KIND, either express or implied.  See the License for the
 *  specific language governing permissions and limitations
 *  under the License.
 */
package generator

import groovy.concurrent.AsyncScope
import groovy.concurrent.Awaitable
import groovy.concurrent.Pool
import groovy.http.HttpBuilder
import groovy.io.FileType
import groovy.text.markup.MarkupTemplateEngine
import groovy.text.markup.TemplateConfiguration

import java.time.Duration
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.TimeUnit

/**
 * Checks the links of a generated site and writes a report of the dead ones.
 * Links within the site are resolved on disk. Remote links are requested concurrently.
 */
class CheckLinks {
    private static final List LINK_PATTERNS = [/\shref=['"](.+?)['"]/, /src=['"](.+?)['"]/]
    private static final int TIMEOUT_SECONDS = 20

    // Links which have either been validated or are dummy links. They are skipped, some
    // because they dramatically increase build time while being most likely ok because
    // generated through changelog parsing.
    private static final List<String> EXCLUDED = [
            'http://issues.apache.org/jira',
            'https://issues.apache.org/jira',
            'target.html',
            'foo.html',
            'mystyle.css',
            '-unreleased.html',   // changelog placeholders generated during a Groovy release
            'http://www.acme.com/cars',
            'http://localhost:8080/groovy/hello.groovy'
    ]

    // Only a few requests are in flight per host so that we neither hammer a site
    // nor trip its rate limiting.
    int maxConcurrent = 32
    int maxPerHost = 4

    File baseDir
    // Extra site roots to resolve local links against. The dev and user sites are
    // generated separately but deployed together under the same domain, so a link
    // from one site into the other only resolves once both are merged on the server.
    // Listing the sibling site's build output here lets those cross-site links be
    // validated instead of reported as false positives.
    List<File> additionalRoots = []

    final Map<File, List> deadLinks = [:]
    // The problem found with each remote link, or an empty string if it is fine.
    private final Map<String, String> remoteProblems = new ConcurrentHashMap<>()
    // Links which failed without an HTTP response, e.g. a timeout or refused connection.
    private final Set<String> unreachable = ConcurrentHashMap.newKeySet()

    private final HttpBuilder http = HttpBuilder.http {
        connectTimeout Duration.ofSeconds(TIMEOUT_SECONDS)
        requestTimeout Duration.ofSeconds(TIMEOUT_SECONDS)
        followRedirects true
    }

    void check() {
        Map<File, List> linksByPage = [:]
        baseDir.eachFileRecurse(FileType.FILES) { File page ->
            if (page.name.endsWith('.html')) linksByPage[page] = extractLinks(page)
        }

        checkRemoteLinks(linksByPage.values().collectMany { links -> links*.link.findAll { isRemote(it) } }.toSet())

        linksByPage.each { page, links ->
            def dead = links.collect { it + [reason: findProblem(it.link, page)] }.findAll { it.reason }
            if (dead) deadLinks[page] = dead
        }
    }

    private static List<Map> extractLinks(File page) {
        def links = []
        page.eachLine('utf-8') { String line, int nb ->
            LINK_PATTERNS.each { regex ->
                (line =~ regex).each { links << [line: nb, link: decodeEntities(it[1])] }
            }
        }
        links.findAll { isCheckable(it.link) }
    }

    private static String decodeEntities(String link) {
        link.replaceAll(/&#(\d+);/) { all, code -> Character.toString(code as int) }.replace('&amp;', '&')
    }

    // Same-page anchors and non-navigational schemes are not checkable links.
    // Values containing whitespace are not real href/src targets either - they are
    // usually fragments of inline JavaScript (e.g. "' + r.url + '") caught by the
    // attribute regex - so skip them rather than treat them as dead links.
    private static boolean isCheckable(String link) {
        !(link.startsWith('#') || link =~ /\s/ || link ==~ /(?i)(mailto|tel|javascript|data):.*/ ||
                EXCLUDED.any { link.startsWith(it) || (!it.startsWith('http') && link.endsWith(it)) })
    }

    private static boolean isRemote(String link) {
        link ==~ /(?i)(https?:)?\/\/.*/
    }

    private String findProblem(String link, File page) {
        if (isRemote(link)) return remoteProblems[link]
        // Anything else is a link into the generated site: verify it exists on disk.
        localTargetExists(link, page) ? '' : 'no such file'
    }

    // We resolve against the built site using File (never by hand-building a
    // "file://" string) so paths containing spaces or other characters that are
    // illegal in a URI - e.g. a CI workspace named "Groovy dev website" - do not
    // spuriously report every local link as dead.
    private boolean localTargetExists(String link, File page) {
        // Drop any fragment (#...) or query (?...) before resolving to a file.
        def path = link.replaceFirst(/[#?].*$/, '')
        if (!path) return true
        try {
            path = URLDecoder.decode(path, 'UTF-8')
        } catch (IllegalArgumentException ignored) {
            // leave the raw path if it is not valid percent-encoding
        }
        boolean rootAbsolute = path.startsWith('/')
        String relPath = rootAbsolute ? path.substring(1) : path
        String currentPath = baseDir.toPath().relativize(page.parentFile.toPath())
        [baseDir, *additionalRoots].any { File root ->
            File base = rootAbsolute ? root : new File(root, currentPath)
            // The web server serves extensionless "clean" URLs (e.g. blog/foo -> blog/foo.html)
            // and directory URLs (foo/ -> foo/index.html), so accept those forms as well.
            ['', '.html', '/index.html'].any { resolves(base, relPath + it) }
        }
    }

    private static boolean resolves(File base, String relPath) {
        // Normalise ".." segments lexically before touching the filesystem: a link such
        // as "../releasenotes/foo.html" from a wiki/ page must resolve against a sibling
        // site root even when that root has no wiki/ directory to traverse back out of.
        new File(base, relPath).toPath().normalize().toFile().exists()
    }

    private void checkRemoteLinks(Set<String> links) {
        println "Checking ${links.size()} remote links"
        checkConcurrently(links, maxPerHost)

        // Connection failures are often transient or a sign of a host pushing back,
        // so give those links a second chance, one at a time per host.
        if (unreachable) {
            def retries = unreachable.toSet()
            unreachable.clear()
            println "Retrying ${retries.size()} unreachable links"
            checkConcurrently(retries, 1)
        }
        if (unreachable) {
            println "${unreachable.size()} links remain unreachable: if that is a lot, check your network connection"
        }
    }

    private void checkConcurrently(Set<String> links, int perHost) {
        // One queue per host, drained by at most perHost tasks. The hosts with
        // the most links take the longest, so they go first.
        def queues = links.groupBy { it.replaceFirst(/^[^\/]*\/\//, '').replaceFirst(/[\/?#].*$/, '').toLowerCase() }
                .values().sort { -it.size() }.collect { new ConcurrentLinkedQueue<String>(it) }
        try (def pool = Pool.fixed(maxConcurrent)) {
            AsyncScope.withScope(pool) { scope ->
                queues.each { queue ->
                    Math.min(perHost, queue.size()).times {
                        scope.async {
                            String link
                            while ((link = queue.poll()) != null) {
                                remoteProblems[link] = findRemoteProblem(link)
                            }
                        }
                    }
                }
            }
        }
    }

    private String findRemoteProblem(String link) {
        try {
            // Treat protocol-relative links (//host/path) as https for remote checking.
            // The fragment is never sent to the server, so leave it out.
            def uri = URI.create((link.startsWith('//') ? 'https:' + link : link).replaceFirst(/#.*$/, ''))
            // HEAD avoids downloading the page, but not all servers support it properly,
            // so only believe a failure if GET agrees.
            if (status('HEAD', uri) < 400) return ''
            return status('GET', uri) == 404 ? '404' : ''
        } catch (IllegalArgumentException e) {
            return "malformed: $e.message"
        } catch (Exception e) {
            unreachable << link
            return "unreachable: ${e.message ?: e.class.simpleName}"
        }
    }

    private int status(String method, URI uri) {
        // The request timeout stops at the response headers, so also bound the whole exchange.
        def result = await Awaitable.orTimeout(http.requestAsync(method, uri), 2 * TIMEOUT_SECONDS, TimeUnit.SECONDS)
        result.status
    }

    void writeReport(File templatesDir, File reportFile) {
        def tplConf = new TemplateConfiguration(autoIndent: true, autoNewLine: true)
        def tplEngine = new MarkupTemplateEngine(this.class.classLoader, templatesDir, tplConf)
        reportFile.parentFile.mkdirs()
        reportFile.setText(tplEngine.createTemplateByPath('deadlinks.groovy').make(deadLinks: deadLinks).toString(), 'utf-8')
        println "Dead links report written at ${reportFile.toPath().toUri()}"
    }

    /**
     * Arguments: site directory, sibling site directory (which may not exist),
     * report template directory, report file.
     */
    static void main(String... args) {
        def (baseDir, siblingSite, templatesDir, reportFile) = args.collect { new File(it) }
        def checkLinks = new CheckLinks(baseDir: baseDir, additionalRoots: siblingSite.directory ? [siblingSite] : [])
        checkLinks.check()
        checkLinks.writeReport(templatesDir, reportFile)
    }
}
