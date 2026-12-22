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

import groovy.json.JsonOutput
import groovy.json.JsonSlurper
import model.Changelog
import model.Issue

class ChangelogParser {
    private static final String JIRA_SERVER = 'https://issues.apache.org/jira'
    private static final String PROJECT_NAME = 'GROOVY'
    private static final int PAGE_SIZE = 100
    private static final String VERSION_PATTERN = /^((1\.)|[234567]\.)/
    public static final Map<String, String> INFO = [
            '1.1.0': 'Unreleased: renamed to 1.5.0',
            '1.9.0': 'Unreleased: renamed to 2.0.0',
            '2.6.0': 'Unreleased: discontinued',
            '7.0.0': 'Unreleased: upcoming new release',
    ]

    static List<Changelog> fetchReleaseNotes(File cacheDirectory) {
        def slurper = new JsonSlurper()
        def versions = slurper.parse("$JIRA_SERVER/rest/api/2/project/$PROJECT_NAME/versions".toURL())
        def versionMap = versions.findAll {
            it.name =~ VERSION_PATTERN &&
                    it.released == true
        }.collectEntries {
            def name = fixName(it.name)
            INFO[name] = "Released: $it.releaseDate"
            [name, it.id]
        }

        def raw = versionMap.collect { name, id ->
            println "Fetching changelog for version $name"
            new Changelog(groovyVersion: name, issues: changelogHTML(id, cacheDirectory))
        }
        createAggregates(raw, versionMap.keySet())
    }

    private static String fixName(String name) {
        String id = name
        String classifier = ''

        int idx = name.indexOf('-')
        if (idx>0) {
            classifier = name.substring(idx)
            id = name - classifier
        }
        if (id.count('.')<2) {
            // groovy 2.0 instead of 2.0.0
            id = "${id}.0"
        }
        "$id$classifier"
    }

    private static List<Changelog> createAggregates(final List<Changelog> changelogs, final Set<String> releasedVersions) {
        def allMajor = changelogs.groupBy {
            def v = it.groovyVersion
            v.contains('-')?v-v.substring(v.indexOf('-')):v
        }.findAll { ver, logs -> ver in releasedVersions || ver in INFO.keySet() } // add some unreleased versions to get aggregate changelog
        allMajor.collect { k,v ->
            def changelog = changelogs.find { it.groovyVersion == k }
            if (!changelog) {
                println "Not found: $k"
                // it's useful to have an aggregate when we haven't done a '.0' release, use '-unreleased' to track
                changelog = new Changelog(groovyVersion: k + '-unreleased', issues:[])
                changelogs << changelog
            }
            v.each {
                changelog.issues = [*changelog.issues, *it.issues].unique().sort { it.id }
            }
        }
        changelogs
    }

    private static List<Issue> changelogHTML(String id, File cacheDir) {
        def cache = new File(cacheDir, "changelog-${id}.json")
        List raw = null
        if (cache.exists()) {
            raw = readCache(cache)
            if (raw == null) {
                println "Discarding invalid cached changelog: $cache"
                cache.delete()
            }
        }
        if (raw == null) {
            raw = fetchIssues(id)
            // write to a temp file then rename, so an interrupted build can't leave a partial cache entry
            def tmp = new File(cacheDir, "changelog-${id}.json.tmp")
            tmp.write(JsonOutput.toJson([version: id, issues: raw]), 'UTF-8')
            if (!tmp.renameTo(cache)) {
                cache.delete()
                tmp.renameTo(cache)
            }
        }
        raw.collect {
            new Issue(id: it.key, type: it.type,
                    description: escapeHtml(it.summary) + (it.breaking ? ' *' : ''))
        }
    }

    // returns null if the cache file isn't a complete changelog written by this class
    private static List readCache(File cache) {
        try {
            def json = new JsonSlurper().parse(cache, 'UTF-8')
            if (json instanceof Map && json.issues instanceof List &&
                    json.issues.every { it instanceof Map && it.key =~ /^$PROJECT_NAME-\d+$/ && it.type && it.summary != null }) {
                return json.issues
            }
        } catch (Exception ignore) {
        }
        null
    }

    // fetch all issues for a fix version via the REST API, failing loudly rather than returning partial data
    private static List fetchIssues(String id) {
        def jql = URLEncoder.encode("project = $PROJECT_NAME AND fixVersion = $id ORDER BY key", 'UTF-8').replace('+', '%20')
        def slurper = new JsonSlurper()
        List result = []
        int total = -1
        while (total < 0 || result.size() < total) {
            def url = "$JIRA_SERVER/rest/api/2/search?jql=$jql&fields=summary,issuetype,labels&startAt=${result.size()}&maxResults=$PAGE_SIZE"
            def json
            try {
                json = slurper.parse(url.toURL())
            } catch (Exception e) {
                throw new IllegalStateException("Unable to fetch changelog for version id $id from $url", e)
            }
            if (!(json instanceof Map) || !(json.issues instanceof List) || !(json.total instanceof Number)) {
                throw new IllegalStateException("Unexpected response fetching changelog for version id $id from $url")
            }
            total = json.total
            if (json.issues.isEmpty() && result.size() < total) {
                throw new IllegalStateException("Incomplete changelog for version id $id: got ${result.size()} of $total issues")
            }
            result.addAll(json.issues.collect {
                [key     : it.key,
                 type    : it.fields.issuetype.name,
                 summary : it.fields.summary,
                 breaking: 'breaking' in it.fields.labels]
            })
        }
        result
    }

    // summaries were previously taken from Jira's HTML-escaped text release notes, so keep escaping them
    private static String escapeHtml(String s) {
        s.replace('&', '&amp;').replace('<', '&lt;').replace('>', '&gt;')
                .replace('"', '&quot;').replace("'", '&#39;')
    }
}
