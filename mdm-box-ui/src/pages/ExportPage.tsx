import { PageHeader } from '@/components/Layout'
import { Empty } from '@/components/ui/alert'
import { Panel, PanelContent } from '@/components/ui/panel'

export function ExportPage() {
  return <><PageHeader title="Экспорт" description="Выгрузка данных из MDM-платформы" />
    <div className="p-6"><Panel><PanelContent><Empty>Раздел в разработке. API пока не реализован.</Empty></PanelContent></Panel></div>
  </>
}
