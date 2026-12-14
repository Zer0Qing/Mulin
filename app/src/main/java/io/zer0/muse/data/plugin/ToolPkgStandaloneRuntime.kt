package io.zer0.muse.data.plugin

internal object ToolPkgStandaloneRuntime {
    // Validate before loading the subpackage so invalid input cannot run its top-level code.
    val arguments = """
        function toolpkg_arguments(input, parameters) {
          const values = Object.create(null);
          const provided = input || {};
          const text = value => typeof value === 'object' ? JSON.stringify(value) : String(value);
          for (const key of Object.keys(provided)) values[key] = text(provided[key]);
          for (const {name, type, required} of parameters) {
            if (!Object.hasOwn(provided, name)) {
              if (required) throw new Error('Missing tool argument: ' + name);
              continue;
            }
            const raw = values[name];
            const trimmed = raw.trim();
            const invalid = () => new TypeError('Invalid tool argument: ' + name + ' (' + type + ')');
            switch (type) {
              case 'string':
                break;
              case 'boolean':
                switch (trimmed.toLowerCase()) {
                  case '1':
                  case 'true':
                    values[name] = true;
                    break;
                  case '0':
                  case 'false':
                    values[name] = false;
                    break;
                  default:
                    throw invalid();
                }
                break;
              case 'number': {
                const value = Number(trimmed);
                if (!/^[+-]?(?:\d+\.?\d*|\.\d+)(?:[eE][+-]?\d+)?$/.test(trimmed) || !Number.isFinite(value)) {
                  throw invalid();
                }
                values[name] = value;
                break;
              }
              case 'integer': {
                if (!/^[+-]?\d+$/.test(trimmed) || trimmed.replace(/^[+-]?0*/, '').length > 19) throw invalid();
                const value = BigInt(trimmed);
                if (value < -9223372036854775808n || value > 9223372036854775807n) throw invalid();
                values[name] = Number(value);
                break;
              }
              case 'array':
              case 'object': {
                let value;
                try {
                  value = JSON.parse(raw);
                } catch (error) {
                  throw invalid();
                }
                const valid = type === 'array'
                  ? Array.isArray(value)
                  : value !== null && typeof value === 'object' && !Array.isArray(value);
                if (!valid) throw invalid();
                values[name] = value;
                break;
              }
              default:
                throw invalid();
            }
          }
          return { ...values };
        }
    """.trimIndent()
}
