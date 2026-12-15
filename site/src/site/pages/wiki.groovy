import generator.DocUtils
import org.asciidoctor.SafeMode
import org.asciidoctor.ast.Document

modelTypes = {
    Document doc
    String title
    String notes
    String imagesoutdir
}

title = doc.structuredDoctitle.main

layout 'layouts/main.groovy', true,
        pageTitle: "The Apache Groovy programming language - Developer docs - $title",
        extraStyles: ['prettify.min.css'],
        extraFooter: contents {
            script(src:relative('js/vendor/prettify.min.js')) { }
            script { yieldUnescaped "document.addEventListener('DOMContentLoaded',prettyPrint)" }
        },
        mainContent: contents {
            // UNSAFE lets an inlined diagram's SVG be read back in. The SECURE
            // default would also turn icons off, so they stay off here: a page's
            // admonitions and icon: macros render as they did before.
            Map options = [attributes:[DOCS_BASEURL:DocUtils.DOCS_BASEURL, imagesoutdir: imagesoutdir, 'icons!': ''], safe: SafeMode.UNSAFE]
            def notesAsHTML = asciidocText(notes,options)
            def matcher = notesAsHTML =~ /<h2 id="(.+?)">(.+?)<\/h2>/
            def sections = [:]
            while (matcher.find()) {
                sections[matcher.group(1)] = matcher.group(2)
            }

            div(id: 'content', class: 'page-1') {
                div(class: 'row') {
                    div(class: 'row-fluid') {
                        div(class: 'col-lg-3') {
                            ul(class: 'nav-sidebar') {
                                if (title.startsWith('GEP-')) {
                                    li {
                                        a(href: 'geps.html', 'GEP index')
                                    }
                                }
                                li(class:'active') {
                                    a(href: '#doc', title)
                                }
                                sections.each { k,v ->
                                    li {
                                        a(href:"#$k", class: 'anchor-link', v)
                                    }
                                }
                            }
                        }

                        div(class: 'col-lg-8 col-lg-pull-0') {
                            a(name:"doc"){}
                            h1(title)
                            def authors = doc.authors*.fullName
                            if (authors.size() == 1) {
                                p {
                                    yield 'Author: '
                                    i(authors[0])
                                }
                            } else if (authors) {
                                p {
                                    yield 'Authors: '
                                    i(authors.join(', '))
                                }
                            }
                            def revInfo = doc.revisionInfo
                            if (revInfo?.date) {
                                p("Last update: ${revInfo.date} (${revInfo.remark?:'no comment'})")
                            }
                            hr()
                            yieldUnescaped notesAsHTML
                        }
                    }
                }
            }
        }
