package dev.tkachuk.adnet.service;

/** Writes metrics in the text format of Prometheus. */
public final class MetricsText {

    private final String prefix;
    private final StringBuilder page = new StringBuilder();

    /** Every name starts with this prefix. */
    public MetricsText(String prefix) {
        this.prefix = prefix;
    }

    /** Something that only grows. Its name gets {@code _total} at the end. */
    public void counter(String name, String help, Number value) {
        family(name + "_total", "counter", help);
        page.append(prefix).append(name).append("_total ").append(value).append('\n');
    }

    /** Something that goes up and down. */
    public void gauge(String name, String help, Number value) {
        family(name, "gauge", help);
        page.append(prefix).append(name).append(' ').append(value).append('\n');
    }

    /** Begins a metric with several values; a {@link #sample} for each has to follow. */
    public void family(String name, String type, String help) {
        page.append("# HELP ")
                .append(prefix)
                .append(name)
                .append(' ')
                .append(help)
                .append('\n');
        page.append("# TYPE ")
                .append(prefix)
                .append(name)
                .append(' ')
                .append(type)
                .append('\n');
    }

    public void sample(String name, String label, String labelValue, Number value) {
        page.append(prefix).append(name).append('{').append(label).append("=\"");
        page.append(labelValue).append("\"} ").append(value).append('\n');
    }

    @Override
    public String toString() {
        return page.toString();
    }
}
