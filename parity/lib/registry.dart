/// A handler runs one fixture case: takes the decoded `input` and returns the value to compare with `expected`.
typedef ParityHandler = Object? Function(Object? input);

/// Suite name -> handler. Each work package registers its suites here (docs/flutter/PARITY.md section 4).
final Map<String, ParityHandler> parityHandlers = <String, ParityHandler>{};
