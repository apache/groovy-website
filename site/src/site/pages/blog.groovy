import generator.DocUtils
import org.asciidoctor.ast.Document

modelTypes = {
    Document doc
    String title
    String notes
    Map<String, String> related
    String imagesoutdir
}

title = doc.structuredDoctitle.combined
def metas = [:]
// Asciidoctor has already escaped these and the template engine escapes attributes too
def unescape = { it.toString().replace('&lt;', '<').replace('&gt;', '>').replace('&amp;', '&') }
if (doc.attributes.keywords) {
    metas.keywords = unescape(doc.attributes.keywords)
}
if (doc.attributes.description) {
    metas.description = unescape(doc.attributes.description)
}

layout 'layouts/main.groovy', true,
        pageTitle: "The Apache Groovy programming language - Blogs - $title",
        extraStyles: ['prettify.min.css'],
        extraMeta: metas,
        extraFooter: contents {
            script(src:relative('js/vendor/prettify.min.js')) { }
            script { yieldUnescaped "document.addEventListener('DOMContentLoaded',prettyPrint)" }
        },
        mainContent: contents {
            // imagesoutdir tells asciidoctor-diagram where to write
            // generated images (e.g. from [plantuml,…] blocks) — it
            // points at the blog *page* dir (blog/…). imagesdir is '.'
            // so it is not prepended to image targets: pre-rendered blog
            // images already carry the `img/` prefix in their macros, and
            // diagram blocks supply it via their target (e.g.
            // [plantuml,img/WordCount,svg]). Both the written file and the
            // emitted <img> reference therefore resolve at blog/img/….
            // Anything other than '.' here double-prefixes the pre-rendered
            // images (img/img/…); pointing imagesoutdir at blog/img/ instead
            // writes diagrams to blog/img/img/… while the reference still
            // points at blog/img/ — see generator's SiteGenerator.groovy.
            Map options = [attributes:[
                    DOCS_BASEURL: DocUtils.DOCS_BASEURL,
                    imagesoutdir: imagesoutdir,
                    imagesdir   : '.'
            ]]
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
                                li {
                                    a(href: './', 'Blog index')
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
                            if (related) {
                                br()
                                ul(class: 'nav-sidebar') {
                                    li(style: 'padding: 0.35em 0.625em; background-color: #eee') {
                                        span('Related posts')
                                    }
                                    related.each { bn, title ->
                                        li {
                                            a(href:"./$bn", title)
                                        }
                                    }
                                }
                            }
                        }

                        div(class: 'col-lg-8 col-lg-pull-0') {
                            a(name:"doc"){}
                            h1(title)
                            p {
                                if (doc.authors) {
                                    div(style: "display:flex;padding:0.2ex") {
                                        def multiple = doc.authors.size() > 1
                                        span("Author${multiple ? 's' : ''}:&nbsp;")
                                        yieldUnescaped doc.authors.collect(DocUtils.&prettyAuthors).join('<span style="width:2ex"></span>')
                                    }
                                }
                                if (doc.revisionInfo?.date) {
                                    br()
                                    def publishDate = DocUtils.prettyDate(doc.revisionInfo.date)
                                    def updateDate = doc.attributes.updated ? DocUtils.prettyDate(doc.attributes.updated?.toString()) : null
                                    span("Published: $publishDate${updateDate ? / (Last updated: $updateDate)/ : ''}")
                                }
                            }
                            hr()
                            yieldUnescaped notesAsHTML
                        }
                    }
                }
            }
        }
