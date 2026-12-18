import unittest

from verify_dev_login_compatibility import supports_approved_login


class DevLoginCompatibilityTest(unittest.TestCase):
    def test_both_login_flows_must_be_available(self):
        compatible = {"apiVersion": 1, "staffApprovedLogin": True, "riderApprovedLogin": True}
        self.assertTrue(supports_approved_login(compatible))
        self.assertFalse(supports_approved_login({"apiVersion": 1, "recommendedBuild": 3}))
        self.assertFalse(supports_approved_login({**compatible, "staffApprovedLogin": False}))
        self.assertFalse(supports_approved_login({**compatible, "riderApprovedLogin": "true"}))
        self.assertFalse(supports_approved_login({**compatible, "apiVersion": True}))
        self.assertFalse(supports_approved_login({**compatible, "apiVersion": 2}))
        self.assertFalse(supports_approved_login([]))


if __name__ == "__main__":
    unittest.main()
