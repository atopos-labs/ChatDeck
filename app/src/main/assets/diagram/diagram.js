async function renderDiagram(source, dark) {
    const container = document.getElementById("diagram");
    try {
        mermaid.initialize({
            startOnLoad: false,
            securityLevel: "strict",
            theme: dark ? "dark" : "default",
            htmlLabels: false,
            maxTextSize: 10000,
            maxEdges: 75,
            suppressErrorRendering: true
        });
        const { svg } = await mermaid.render("reply-diagram", source, container);
        container.innerHTML = svg;
        const reportHeight = () => DiagramSize.result(Math.ceil(container.getBoundingClientRect().height));
        reportHeight();
        new ResizeObserver(reportHeight).observe(container);
    } catch {
        DiagramSize.result(-1);
    }
}
