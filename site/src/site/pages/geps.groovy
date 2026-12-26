import generator.SiteGenerator

layout 'layouts/main.groovy', true,
        pageTitle: "The Apache Groovy programming language - GEPs",
        mainContent: contents {
            String JIRA_SERVER = 'https://issues.apache.org/jira'
            def sorted = list.sort{ (it.key - 'GEP-').toInteger() }
            div(id: 'content', class: 'page-1') {
                div(class: 'row') {
                    div(class: 'row-fluid') {
                        div(class: 'col-lg-3') {
                            ul(class: 'nav-sidebar') {
                                li(class:'active') {
                                    a(href: '#gep', "GEPs")
                                }
                                sorted.each { gep ->
                                    li { a(href: "#$gep.key", class: 'anchor-link', "$gep.key") }
                                }
                            }
                        }

                        div(class: 'col-lg-8 col-lg-pull-0') {
                            h1('GEPs for Groovy')
                            p 'Here you can find the GEPs for the Groovy programming language:'
                            ul {
                                sorted.each { gep ->
                                    def details = []
                                    def status = gep.value.Status
                                    if (status) details << "Status: ${status}"
                                    if ('draft'.equalsIgnoreCase(status?.toString()) && gep.value['Last modification']) {
                                        details << "Last modification: ${gep.value['Last modification']}"
                                    }
                                    if (gep.value.Target) details << "Target: ${gep.value.Target}"
                                    if (gep.value.Comment) details << "Comment: ${gep.value.Comment}"
                                    li(id: gep.key) {
                                        a(href: "${gep.key}.html", "$gep.key: $gep.value.subtitle")
                                        if (!details.isEmpty()) {
                                            p(class: 'gep-meta', details.join(' | '))
                                        }
                                    }
                                }
                            }
                            def jql = '(labels=GEP%20or%20component=GEP)%20and%20project=GROOVY%20order%20by%20key%20desc'
                            def jiraGeps = SiteGenerator.fetchJson("$JIRA_SERVER/rest/api/2/search?jql=$jql&fields=summary,status&maxResults=100")
                            if (jiraGeps) {
                                p 'In addition, smaller GEPs are tracked as issues in Jira:'
                                ul {
                                    jiraGeps.issues.each { gep ->
                                        li {
                                            a(href: "$JIRA_SERVER/browse/$gep.key", "$gep.key: $gep.fields.summary")
                                            if (gep.fields.status?.statusCategory?.key != 'done') {
                                                yield ' (open)'
                                            }
                                        }
                                    }
                                }
                            } else {
                                // Jira couldn't be reached, but that shouldn't stop the site from being published
                                p {
                                    yield 'In addition, smaller GEPs are '
                                    a(href: "$JIRA_SERVER/issues/?jql=$jql", 'tracked as issues in Jira')
                                    yield '.'
                                }
                            }
                        }
                    }
                }
            }
        }
