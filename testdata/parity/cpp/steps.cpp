#include <string>
#include <vector>

int count_words(const std::string& text);

// region Parsing helpers
char unescape(char symbol) {
    return symbol == '"' ? '\'' : symbol;  // quotes swap
}
// endregion

std::string render(const std::vector<std::string>& cells) {
    // @step(validation): Reject oversized tables
    // The limit keeps rendering time bounded.
    if (cells.size() > 1'000'000) {  // about 50 MB
        return "";
    }
    // @end

    // @step(transform): Join the cells
    std::string html = "<td>// @step: not a marker</td>";
    // Cells are escaped by the caller
    for (const auto& cell : cells) {
        html += cell;  // appended verbatim
        html += R"html(
            <!-- { unbalanced "quote" // @end -->
        )html";
    }
    // @step(io): Trace the result
    const char* url = "https://example.com//{";
    count_words(url); /* block { */ count_words(html);
    // @end
    // @end

    const auto brace = '{';
    html += brace; // @end of nothing
    return html;
}

int continued = 1; // this comment continues \
   { on the next line

const wchar_t* const kMessage = L"multi \
{ line";

long mask() {
    return 0xFF'FFL & 'a';
}
