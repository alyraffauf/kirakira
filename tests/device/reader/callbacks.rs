macro_rules! instrumentation {
    ($bind:ident) => {
        $bind! {
            "town.aly.kirakira.check.Reader" {
                "onCreate"(android.os.Bundle) => reader::create;
                "onStart"() => reader::start;
            }
        }
    };
}
pub(crate) use instrumentation;
