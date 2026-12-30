import sys,unittest
from pathlib import Path
sys.path.insert(0, str(Path(__file__).resolve().parents[1]/"phone-bench"))
import m4_gate as gate


def fixture():
    rows=[dict(kind=name,index=i,ok=True,total=130) for _ in range(3) for i,name in enumerate(gate.PLAN)]
    case=dict(steps_in_plan=20,rounds=[dict(completed=True,timed_steps=20)]*3,measurements=rows,
              per_step=dict(total=dict(n=60,p50=130,p95=130)))
    return dict(app=dict(version_code=297,package="dev.hoshino.app"),hoshino=dict(settings_20=case)),case


class PhoneGateTest(unittest.TestCase):
    def test_rejects_hiding_tail(self):
        report,case=fixture()
        for row in case['measurements'][:4]:row['total']=700
        with self.assertRaises(ValueError):gate.assess(report,297)
        case['per_step']['total']['p95']=700
        self.assertEqual(gate.assess(report,297)['status'],'FAIL')

    def test_checks_build_and_exact_actions(self):
        report,case=fixture()
        self.assertEqual(gate.assess(report,297)['status'],'PASS')
        with self.assertRaises(ValueError):gate.assess(report,296)
        case['measurements'][1]['kind']='tap'
        with self.assertRaises(ValueError):gate.assess(report,297)

    def test_empty_and_failed_are_not_passes(self):
        report,case=fixture()
        case['measurements'][40]['ok']=False
        with self.assertRaises(ValueError):gate.assess(report,297)
        case['measurements']=[]
        with self.assertRaises(ValueError):gate.assess(report,297)
