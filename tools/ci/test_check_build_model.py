import unittest

import check_build_model


class CheckBuildModelTest(unittest.TestCase):
    def test_feature_module_depending_on_shared_data_is_rejected(self):
        model = {
            ":shared:feature:settings": {
                "dependencies": {
                    "commonMainImplementation": [":shared:data", ":shared:domain"],
                }
            }
        }
        with self.assertRaisesRegex(ValueError, r":shared:feature:settings.*:shared:data"):
            check_build_model.check_dependencies(model)

    def test_feature_module_depending_on_shared_data_api_is_allowed(self):
        model = {
            ":shared:feature:settings": {
                "dependencies": {
                    "commonMainImplementation": [":shared:data-api", ":shared:domain"],
                    "commonTestImplementation": [":shared:data-testing"],
                }
            }
        }
        check_build_model.check_dependencies(model)


if __name__ == "__main__":
    unittest.main()
