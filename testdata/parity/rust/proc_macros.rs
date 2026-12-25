//! Derive and attribute macros of the sample crate.

use proc_macro::TokenStream;

/// Implements `Describe` by listing the fields.
#[proc_macro_derive(Describe, attributes(describe))]
pub fn derive_describe(input: TokenStream) -> TokenStream {
    expand_describe(input)
        .unwrap_or_else(|error| error.into_compile_error())
        .into()
}

#[proc_macro_derive(Builder)]
pub fn derive_builder(input: TokenStream) -> TokenStream {
    expand_builder(input)
}

#[proc_macro_attribute]
pub fn traced(options: TokenStream, item: TokenStream) -> TokenStream {
    expand_traced(options, item)
}

#[proc_macro]
pub fn sql(query: TokenStream) -> TokenStream {
    expand_sql(query)
}
